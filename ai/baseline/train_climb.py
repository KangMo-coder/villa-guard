"""AI-14 월담 학습·평가: (B) 월담 이진 모델 vs (A) 문 앞 + 월담 4클래스 통합 모델

사용법 (Colab 예시, 레포의 ai/baseline 폴더에서):
  # (B) 월담 이진, Fold 1(테스트 PLACE03), seed 3개
  python train_climb.py --mode binary --climb <월담 npz 폴더> --fold 1 --seeds 0 1 2 \
      --exclude-clips ../labeling/exclude_clips.csv
  # (A) 통합 4클래스 (문 앞 npz 필요)
  python train_climb.py --mode unified --climb <월담 npz 폴더> --door <문 앞 npz 폴더> --fold 1 --seeds 0 1 2 \
      --exclude-clips ../labeling/exclude_clips.csv

#17 11/1 결정 반영:
  - 분할: 장소 2-fold. Fold 1 = 테스트 PLACE03, Fold 2 = 테스트 PLACE01. 나머지 장소는 학습.
    월담 npz의 train/val/test를 합친 뒤 place로 다시 나눔. val은 학습 장소 안에서 group(장면) 단위 15%, 조기 종료에만 사용.
  - 필터(구간 단위, 모든 클래스 동일): 빈 프레임 > 20%, 골반 점프 > 3, 좌표 크기 > 10 → 제외, 장소·클래스별 개수 기록
  - 다리 결측: 필터 대신 증강(모든 클래스에서 무릎·발목 무작위 제거) + 테스트 월담 다리 제거 평가
  - 클래스 비율: 세부 클래스 기준 가중치 (step_over·climb_wall·pulling·walking, 통합은 문 앞 3클래스 포함)
  - 통합(A): 문 앞 구간 일부(기본 50%)에서 도어락 점 무작위 결측 + 도어락 전부 제거 평가 (명세 AI-14)
  - --exclude-clips: 추적 오류 클립을 npz에서 빼고 학습 (재추출 전에도 사용 가능)

학습 코드(GRU, 기본 증강, 예측)는 train_baseline.py를 그대로 import 한다.
결과: runs_climb/<시각>_<mode>_fold<k>/ report.json, report.txt (seed별 + 평균 ± 표준편차)
"""
import argparse
import csv
import json
import os
import time
from collections import Counter, defaultdict

import numpy as np
import torch
import torch.nn as nn

from train_baseline import GRUClassifier, augment, load, pr_auc, predict

CLIMB_FINE = ["step_over", "climb_wall", "pulling", "walking"]  # extract_pose.FINE_CLASSES 순서
LEG_JOINTS = [10, 11, 13, 14]  # RKnee RAnkle LKnee LAnkle (prepare_door_dataset.JOINTS)
MIDHIP, DOORLOCK = 8, 15
FOLDS = {1: "PLACE03", 2: "PLACE01"}


# ───────────────────────── 데이터 ─────────────────────────

def load_split_dir(d):
    parts = [load(os.path.join(d, f"{s}.npz")) for s in ("train", "val", "test") if os.path.exists(os.path.join(d, f"{s}.npz"))]
    if not parts:
        raise SystemExit(f"npz가 없습니다: {d}")
    return {k: np.concatenate([p[k] for p in parts]) for k in parts[0]}


def subset(d, m):
    return {k: v[m] for k, v in d.items()}


def read_exclude(paths):
    out = set()
    for p in paths:
        with open(p, newline="", encoding="utf-8-sig") as f:
            for r in csv.DictReader(f):
                v = os.path.basename((r.get("video") or "").strip())
                if v:
                    out.add(v)
                    out.add(os.path.splitext(v)[0])
    return out


def window_flags(X, empty_thr=0.2, jump_thr=3.0, coord_thr=10.0):
    """구간마다 (빈 프레임 비율 초과, 골반 점프 초과, 좌표 크기 초과) 플래그. X: (N,T,16,3), 신뢰도 0 = 결측"""
    conf = X[..., :15, 2].astype(np.float32)
    empty = (conf.max(-1) == 0).mean(1) > empty_thr
    hip = X[:, :, MIDHIP, :2].astype(np.float32)
    ok = X[:, :, MIDHIP, 2] > 0
    step = np.linalg.norm(np.diff(hip, axis=1), axis=-1)
    step[~(ok[:, 1:] & ok[:, :-1])] = 0
    jump = step.max(1) > jump_thr
    coord = np.abs(X[..., :15, :2].astype(np.float32)).max((1, 2, 3)) > coord_thr
    return empty, jump, coord


def apply_filters(d, name, cls_names, log, empty_thr=0.2):
    empty, jump, coord = window_flags(d["X"], empty_thr=empty_thr)
    bad = empty | jump | coord
    stat = defaultdict(lambda: Counter())
    for i in range(len(bad)):
        key = f"{d['place'][i]}/{cls_names[i]}"
        stat[key]["전체"] += 1
        stat[key][f"빈 프레임>{empty_thr:.0%}"] += int(empty[i])
        stat[key]["골반 점프>3"] += int(jump[i])
        stat[key]["좌표 크기>10"] += int(coord[i])
        stat[key]["제외(합)"] += int(bad[i])
    log[name] = {k: dict(v) for k, v in sorted(stat.items())}
    return subset(d, ~bad)


def group_val_split(groups, places, ratio, seed):
    """학습 장소 안에서 장소별로 group(장면) 15%를 val로. group이 2개 이하인 장소는 전부 학습."""
    rng = np.random.RandomState(seed)
    val_groups = set()
    for pl in sorted(set(places)):
        gs = sorted(set(groups[places == pl]))
        if len(gs) <= 2:
            continue
        rng.shuffle(gs)
        val_groups.update(gs[:max(1, round(len(gs) * ratio))])
    return np.isin(groups, list(val_groups))


# ───────────────────────── 증강 ─────────────────────────

def drop_legs(x, p):
    """무릎·발목 4개 중 2~4개를 연속 구간(길이 30~100%) 동안 제거. 담에 하체가 가려지는 장면 흉내."""
    b, t = x.shape[:2]
    for i in torch.nonzero(torch.rand(b) < p).flatten().tolist():
        n = int(torch.randint(2, 5, (1,)))
        joints = [LEG_JOINTS[j] for j in torch.randperm(4)[:n].tolist()]
        ln = int(t * (0.3 + 0.7 * torch.rand(1)))
        s = int(torch.randint(0, t - ln + 1, (1,)))
        x[i, s:s + ln, joints, :] = 0
    return x


def drop_doorlock(x, is_door, p):
    m = is_door & (torch.rand(x.shape[0]) < p)
    x[m, :, DOORLOCK, :] = 0
    return x


# ───────────────────────── 평가 ─────────────────────────

def cls_metrics(y, pred, names):
    k = len(names)
    cm = np.zeros((k, k), dtype=int)
    for t, p in zip(y, pred):
        cm[t, p] += 1
    per = {}
    for c in range(k):
        tp = cm[c, c]
        prec = tp / cm[:, c].sum() if cm[:, c].sum() else 0.0
        rec = tp / cm[c].sum() if cm[c].sum() else 0.0
        f1 = 2 * prec * rec / (prec + rec) if prec + rec else 0.0
        per[names[c]] = {"precision": round(float(prec), 3), "recall": round(float(rec), 3), "f1": round(float(f1), 3), "n": int(cm[c].sum())}
    present = [v["f1"] for v in per.values() if v["n"] > 0]
    return {"accuracy": round(float((pred == y).mean()), 3) if len(y) else None,
            "macro_f1": round(float(np.mean(present)), 3) if present else None,
            "per_class": per, "confusion(행=정답,열=예측)": cm.tolist()}


def climb_report(d, prob_climb, th=0.5):
    """월담 테스트 장소: 월담 P/R/F1, PR-AUC, 세부 클래스별 '월담으로 판정한 비율'"""
    y = d["y"].astype(int)
    pred = (prob_climb >= th).astype(int)
    tp, fp, fn = int(((pred == 1) & (y == 1)).sum()), int(((pred == 1) & (y == 0)).sum()), int(((pred == 0) & (y == 1)).sum())
    prec = tp / (tp + fp) if tp + fp else 0.0
    rec = tp / (tp + fn) if tp + fn else 0.0
    out = {"n": int(len(y)), "월담 n": int(y.sum()),
           "월담 precision": round(prec, 3), "월담 recall": round(rec, 3),
           "월담 F1": round(2 * prec * rec / (prec + rec), 3) if prec + rec else 0.0,
           "월담 PR-AUC": round(pr_auc(y, prob_climb), 3)}
    out["세부별 월담 판정 비율"] = {CLIMB_FINE[f]: {"n": int((d["y_fine"] == f).sum()),
                                           "월담 판정": round(float(pred[d["y_fine"] == f].mean()), 3)}
                                 for f in range(len(CLIMB_FINE)) if (d["y_fine"] == f).any()}
    for dn in np.unique(d["day_night"]):
        m = d["day_night"] == dn
        if y[m].sum():
            out[f"월담 recall ({dn})"] = round(float(pred[m & (y == 1)].mean()), 3)
    return out


def strip(X, joints):
    X = X.copy()
    X[:, :, joints, :] = 0
    return X


# ───────────────────────── 학습 ─────────────────────────

def train_one(args, seed, tr, va, n_cls, sample_w, device, run_dir, val_score):
    torch.manual_seed(seed)
    np.random.seed(seed)
    model = GRUClassifier(n_joints=tr["X"].shape[2], n_ch=tr["X"].shape[3], hidden=args.hidden, n_cls=n_cls).to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=args.epochs)
    lossf = nn.CrossEntropyLoss(reduction="none")
    Xtr = torch.from_numpy(tr["X"].astype(np.float32))
    ytr = torch.from_numpy(tr["yy"].astype(np.int64))
    wtr = torch.from_numpy(sample_w.astype(np.float32))
    is_door = torch.from_numpy(tr["is_door"])
    best, best_ep, hist = -1.0, 0, []
    path = os.path.join(run_dir, f"best_seed{seed}.pt")
    for ep in range(1, args.epochs + 1):
        model.train()
        perm = torch.randperm(len(Xtr))
        tot = 0.0
        for i in range(0, len(perm), args.bs):
            b = perm[i:i + args.bs]
            xb = augment(Xtr[b])
            xb = drop_legs(xb, args.leg_drop)
            if args.mode == "unified":
                xb = drop_doorlock(xb, is_door[b], args.doorlock_drop)
            out = model(xb.to(device))
            w = wtr[b].to(device)
            loss = (lossf(out, ytr[b].to(device)) * w).sum() / w.sum()
            opt.zero_grad()
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            tot += loss.item() * len(b)
        sched.step()
        s = val_score(model)
        hist.append({"epoch": ep, "loss": round(tot / len(Xtr), 4), "val": s})
        print(f"  [seed {seed}] epoch {ep:2d}  loss {tot / len(Xtr):.4f}  val {s:.3f}")
        if s > best:
            best, best_ep = s, ep
            torch.save(model.state_dict(), path)
    model.load_state_dict(torch.load(path, map_location=device))
    return model, {"best_val": round(best, 3), "best_epoch": best_ep, "history": hist}


def summarize(vals):
    vals = [v for v in vals if v is not None and not (isinstance(v, float) and np.isnan(v))]
    if not vals:
        return None
    return f"{np.mean(vals):.3f} ± {np.std(vals, ddof=1) if len(vals) > 1 else 0:.3f}"


def main():
    ap = argparse.ArgumentParser(description="AI-14 월담 학습·평가")
    ap.add_argument("--mode", choices=["binary", "unified"], required=True,
                    help="binary=(B) 월담 이진 / unified=(A) 문 앞 3클래스 + 월담 = 4클래스")
    ap.add_argument("--climb", required=True, help="월담 npz 폴더 (train/val/test.npz, extract_pose 출력)")
    ap.add_argument("--door", default="", help="문 앞 npz 폴더 (unified에서 필요, prepare_door_dataset 출력)")
    ap.add_argument("--fold", type=int, choices=[1, 2], default=1, help="1=테스트 PLACE03, 2=테스트 PLACE01")
    ap.add_argument("--test-place", default="", help="--fold 대신 테스트 장소 직접 지정 (예: PLACE08)")
    ap.add_argument("--exclude-clips", nargs="*", default=[], help="제외 목록 CSV (열: video, reason)")
    ap.add_argument("--no-filter", action="store_true", help="필터(빈 프레임·골반 점프·좌표 크기) 끄기")
    ap.add_argument("--empty-thr", type=float, default=0.2, help="빈 프레임 비율이 이보다 크면 제외 (기본 0.2)")
    ap.add_argument("--val-ratio", type=float, default=0.15)
    ap.add_argument("--leg-drop", type=float, default=0.5, help="무릎·발목 제거 증강 확률 (0이면 끔)")
    ap.add_argument("--doorlock-drop", type=float, default=0.5, help="unified: 문 앞 구간 도어락 결측 확률")
    ap.add_argument("--th", type=float, default=0.5, help="월담 판정 임계값")
    ap.add_argument("--seeds", type=int, nargs="+", default=[0])
    ap.add_argument("--epochs", type=int, default=20)
    ap.add_argument("--bs", type=int, default=256)
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--hidden", type=int, default=128)
    ap.add_argument("--out", default="runs_climb")
    args = ap.parse_args()
    device = "cuda" if torch.cuda.is_available() else "cpu"
    test_place = args.test_place or FOLDS[args.fold]
    tag = f"{args.mode}_test{test_place}"
    run_dir = os.path.join(args.out, f"{time.strftime('%Y%m%d_%H%M%S')}_{tag}")
    os.makedirs(run_dir, exist_ok=True)
    print("device:", device, "| 모드:", args.mode, "| 테스트 장소:", test_place)
    log = {"args": vars(args), "test_place": test_place}

    # ── 월담 데이터: 합치기 → 제외 클립 → 필터 → 장소 분할 ──
    c = load_split_dir(args.climb)
    excl = read_exclude(args.exclude_clips)
    if excl:
        m = np.array([(cl in excl) or (os.path.splitext(cl)[0] in excl) for cl in c["clip"]])
        log["제외 클립"] = {cl: int((c["clip"] == cl).sum()) for cl in np.unique(c["clip"][m])}
        print(f"제외 클립 {len(log['제외 클립'])}개, 구간 {int(m.sum())}개 제외: {sorted(log['제외 클립'])}")
        c = subset(c, ~m)
    else:
        log["제외 클립"] = "없음 (추적 오류 클립이 섞여 있을 수 있음)"
    c_all = c  # 필터 전 (테스트를 필터 없이도 평가하기 위해 보관)
    if not args.no_filter:
        c = apply_filters(c, "월담", [CLIMB_FINE[f] for f in c["y_fine"]], log.setdefault("필터", {}), args.empty_thr)
    if test_place not in set(c["place"]):
        raise SystemExit(f"테스트 장소 {test_place}가 데이터에 없습니다: {sorted(set(c['place']))}")
    c_te = subset(c, c["place"] == test_place)
    c_te_all = subset(c_all, c_all["place"] == test_place)
    c_trall = subset(c, c["place"] != test_place)
    vmask = group_val_split(c_trall["group"], c_trall["place"], args.val_ratio, 0)
    c_tr, c_va = subset(c_trall, ~vmask), subset(c_trall, vmask)
    def count(d):
        return {f"{pl}/{CLIMB_FINE[f]}": int(n) for (pl, f), n in sorted(Counter(zip(d["place"], d["y_fine"].tolist())).items())}
    log["분할(월담)"] = {"train": count(c_tr), "val": count(c_va), "test": count(c_te), "test(필터 없음)": count(c_te_all),
                       "val 장면": sorted(set(c_va["group"]))}
    print("월담 train:", count(c_tr))
    print("월담 val  :", count(c_va))
    print("월담 test :", count(c_te))

    # ── 모드별 학습 데이터 구성 ──
    if args.mode == "binary":
        names = ["음성", "월담"]
        for d in (c_tr, c_va, c_te):
            d["yy"] = d["y"].astype(int)
            d["is_door"] = np.zeros(len(d["y"]), bool)
            d["wkey"] = np.array([CLIMB_FINE[f] for f in d["y_fine"]])
        tr, va = c_tr, c_va
    else:
        if not args.door:
            raise SystemExit("--mode unified에는 --door(문 앞 npz 폴더)가 필요합니다")
        names = ["정상", "전조", "침입 시도", "월담"]
        door = {s: load(os.path.join(args.door, f"{s}.npz")) for s in ("train", "val", "test")}
        if not args.no_filter:
            for s in door:
                door[s] = apply_filters(door[s], f"문 앞 {s}", [names[v] for v in door[s]["y"]], log["필터"], args.empty_thr)
        for d in door.values():
            d["yy"] = d["y"].astype(int)
            d["is_door"] = np.ones(len(d["y"]), bool)
            d["wkey"] = np.array([f"문앞:{names[v]}" for v in d["y"]])
        for d in (c_tr, c_va, c_te):
            d["yy"] = np.where(d["y"] == 1, 3, 0)  # 월담 → 3, pulling·walking → 정상
            d["is_door"] = np.zeros(len(d["y"]), bool)
            d["wkey"] = np.array([CLIMB_FINE[f] for f in d["y_fine"]])
        keys = ["X", "yy", "is_door", "wkey"]
        tr = {k: np.concatenate([door["train"][k], c_tr[k]]) for k in keys}
        va = {k: np.concatenate([door["val"][k], c_va[k]]) for k in keys}
        log["분할(문 앞)"] = {s: int(len(door[s]["y"])) for s in door}

    # 세부 클래스 기준 가중치: 각 세부 클래스의 가중치 합이 같아지도록
    cnt = Counter(tr["wkey"].tolist())
    sample_w = np.array([len(tr["wkey"]) / (len(cnt) * cnt[k]) for k in tr["wkey"]])
    log["가중치(세부 클래스)"] = {k: round(len(tr["wkey"]) / (len(cnt) * n), 3) for k, n in sorted(cnt.items())}
    print("세부 클래스 가중치:", log["가중치(세부 클래스)"])

    def val_score(model):
        p = predict(model, va["X"], device)
        if args.mode == "binary":
            pred = (p[:, 1] >= args.th).astype(int)
            y = va["yy"]
            tp, fp, fn = ((pred == 1) & (y == 1)).sum(), ((pred == 1) & (y == 0)).sum(), ((pred == 0) & (y == 1)).sum()
            return float(2 * tp / (2 * tp + fp + fn)) if tp else 0.0
        return cls_metrics(va["yy"], p.argmax(1), names)["macro_f1"] or 0.0

    results = []
    t0 = time.time()
    for seed in args.seeds:
        model, info = train_one(args, seed, tr, va, len(names), sample_w, device, run_dir, val_score)
        r = {"seed": seed, **{k: v for k, v in info.items() if k != "history"}}
        pc = predict(model, c_te["X"], device)
        prob_climb = pc[:, 1] if args.mode == "binary" else pc[:, 3]
        r["월담 테스트"] = climb_report(c_te, prob_climb, args.th)
        if not args.no_filter:
            pa = predict(model, c_te_all["X"], device)
            r["월담 테스트(필터 없음)"] = climb_report(c_te_all, pa[:, 1] if args.mode == "binary" else pa[:, 3], args.th)
        legless = predict(model, strip(c_te["X"], LEG_JOINTS), device)
        r["월담 테스트(다리 제거)"] = climb_report(c_te, legless[:, 1] if args.mode == "binary" else legless[:, 3], args.th)
        if args.mode == "unified":
            dte = door["test"]
            pd_ = predict(model, dte["X"], device)
            r["문 앞 테스트(4클래스 예측)"] = cls_metrics(dte["yy"], pd_.argmax(1), names)
            r["문 앞 테스트를 월담으로 판정한 비율"] = round(float((pd_.argmax(1) == 3).mean()), 3)
            pd_nl = predict(model, strip(dte["X"], [DOORLOCK]), device)
            r["문 앞 테스트(도어락 제거)"] = cls_metrics(dte["yy"], pd_nl.argmax(1), names)
            r["문 앞 테스트(도어락 제거)를 월담으로 판정한 비율"] = round(float((pd_nl.argmax(1) == 3).mean()), 3)
        results.append(r)
        cr = r["월담 테스트"]
        print(f"[seed {seed}] 월담 F1 {cr['월담 F1']}  P {cr['월담 precision']}  R {cr['월담 recall']}  "
              f"PR-AUC {cr['월담 PR-AUC']}  | 다리 제거 R {r['월담 테스트(다리 제거)']['월담 recall']}  "
              f"| 세부 {cr['세부별 월담 판정 비율']}")
        if args.mode == "unified":
            dm, dn_ = r["문 앞 테스트(4클래스 예측)"], r["문 앞 테스트(도어락 제거)"]
            print(f"          문 앞 침입 시도 F1 {dm['per_class']['침입 시도']['f1']} → 도어락 제거 {dn_['per_class']['침입 시도']['f1']}  "
                  f"| 문 앞→월담 오판 {r['문 앞 테스트를 월담으로 판정한 비율']} → 도어락 제거 {r['문 앞 테스트(도어락 제거)를 월담으로 판정한 비율']}")

    # ── seed 평균 ──
    def pick(path):
        out = []
        for r in results:
            v = r
            for k in path:
                v = v.get(k) if isinstance(v, dict) else None
            out.append(v)
        return out
    summ = {"월담 F1": summarize(pick(["월담 테스트", "월담 F1"])),
            "월담 precision": summarize(pick(["월담 테스트", "월담 precision"])),
            "월담 recall": summarize(pick(["월담 테스트", "월담 recall"])),
            "월담 PR-AUC": summarize(pick(["월담 테스트", "월담 PR-AUC"])),
            "월담 recall(다리 제거)": summarize(pick(["월담 테스트(다리 제거)", "월담 recall"]))}
    if not args.no_filter:
        for k in ("월담 F1", "월담 precision", "월담 recall", "월담 PR-AUC"):
            summ[f"[필터 없는 테스트] {k}"] = summarize(pick(["월담 테스트(필터 없음)", k]))
    for f in CLIMB_FINE:
        v = summarize(pick(["월담 테스트", "세부별 월담 판정 비율", f, "월담 판정"]))
        if v:
            summ[f"{f} → 월담 판정 비율"] = v
    if args.mode == "unified":
        summ["문 앞 침입 시도 F1"] = summarize(pick(["문 앞 테스트(4클래스 예측)", "per_class", "침입 시도", "f1"]))
        summ["문 앞 침입 시도 F1(도어락 제거)"] = summarize(pick(["문 앞 테스트(도어락 제거)", "per_class", "침입 시도", "f1"]))
        summ["문 앞 macro-F1(3클래스, 4클래스 모델)"] = summarize(pick(["문 앞 테스트(4클래스 예측)", "macro_f1"]))
        summ["문 앞→월담 오판 비율"] = summarize(pick(["문 앞 테스트를 월담으로 판정한 비율"]))
        summ["문 앞→월담 오판 비율(도어락 제거)"] = summarize(pick(["문 앞 테스트(도어락 제거)를 월담으로 판정한 비율"]))
    log["요약(seed 평균 ± 표준편차)"] = summ
    log["seed별"] = results
    log["학습 시간(분)"] = round((time.time() - t0) / 60, 1)
    with open(os.path.join(run_dir, "report.json"), "w", encoding="utf-8") as fp:
        json.dump(log, fp, ensure_ascii=False, indent=2, default=lambda o: o.tolist() if hasattr(o, "tolist") else str(o))
    lines = [f"[{tag}] seeds {args.seeds}  제외 클립 {log['제외 클립'] if isinstance(log['제외 클립'], str) else len(log['제외 클립'])}"]
    lines += [f"  {k}: {v}" for k, v in summ.items()]
    with open(os.path.join(run_dir, "report.txt"), "w", encoding="utf-8") as fp:
        fp.write("\n".join(lines))
    print("\n".join(lines))
    print("저장:", os.path.abspath(run_dir))


if __name__ == "__main__":
    main()
