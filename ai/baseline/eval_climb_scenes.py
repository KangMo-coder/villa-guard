"""AI-14 장면 단위 평가 + 장면 부트스트랩 95% 신뢰구간 (#65 11/2 요청)

train_climb.py가 저장한 모델(best_seed*.pt)로 테스트 장소를 다시 예측한다. 재학습하지 않는다.
테스트는 '필터 없는' 전체 구간을 쓴다 (리포트 대표값 기준, #65 결정 3).

사용법 (ai/baseline 폴더에서):
  python eval_climb_scenes.py --climb <월담 npz 폴더> --runs runs_climb/<Fold1 통합 폴더> runs_climb/<Fold2 통합 폴더>
  # 실행 폴더를 여러 개 주면 각각 + 전체(두 fold 합침) 결과를 낸다

지표
  - 구간 단위 월담 F1·정밀도·재현율 (필터 없는 테스트)
  - 클립 단위 (알림 기준)
      월담 탐지율   : 월담 구간이 있는 클립 중, 월담 구간 안에서 한 번이라도 월담으로 판정한 비율
      걷기 오알림율 : 걷기 구간이 있는 클립 중, 걷기 구간에서 한 번이라도 월담으로 판정한 비율
      당기기 오알림율: 당기기(pulling) 구간이 있는 클립 중, 같은 방식
  - 95% 신뢰구간: 장면(group = 같은 장면의 cam01·cam02) 단위로 복원 추출(부트스트랩).
    표본마다 seed별 값을 구해 평균 → 그 분포의 2.5%·97.5% 백분위수
결과: 각 실행 폴더에 scenes.json·scenes.txt, 여러 개면 --out 폴더에 합친 결과
"""
import argparse
import json
import os
from collections import defaultdict

import numpy as np
import torch

from train_baseline import GRUClassifier, predict
from train_climb import CLIMB_FINE, load_split_dir, read_exclude, subset, window_flags

PULL, WALK = CLIMB_FINE.index("pulling"), CLIMB_FINE.index("walking")


def load_test(climb_dir, run_args, test_place):
    c = load_split_dir(climb_dir)
    excl = read_exclude([p for p in run_args.get("exclude_clips") or [] if os.path.exists(p)])
    if run_args.get("exclude_clips") and not excl:
        print("※ report.json의 제외 목록 CSV를 찾지 못했습니다. --exclude-clips로 직접 지정하세요.")
    if excl:
        c = subset(c, ~np.array([(cl in excl) or (os.path.splitext(cl)[0] in excl) for cl in c["clip"]]))
    t = subset(c, c["place"] == test_place)
    empty, jump, coord = window_flags(t["X"], empty_thr=run_args.get("empty_thr", 0.2))
    t["filtered_out"] = empty | jump | coord
    return t


def run_probs(run_dir, t, run_args, device):
    unified = run_args["mode"] == "unified"
    probs = {}
    for f in sorted(os.listdir(run_dir)):
        if f.startswith("best_seed") and f.endswith(".pt"):
            seed = int(f[len("best_seed"):-3])
            m = GRUClassifier(n_joints=t["X"].shape[2], n_ch=t["X"].shape[3], hidden=run_args.get("hidden", 128),
                              n_cls=4 if unified else 2).to(device)
            m.load_state_dict(torch.load(os.path.join(run_dir, f), map_location=device))
            p = predict(m, t["X"], device)
            probs[seed] = p[:, 3] if unified else p[:, 1]
    if not probs:
        raise SystemExit(f"모델 파일(best_seed*.pt)이 없습니다: {run_dir}")
    return probs


def metrics(y, yf, clip, pred, idx=None):
    """idx: 사용할 구간 인덱스(부트스트랩). 반환: 구간 F1/P/R, 클립 단위 탐지율·오알림율"""
    if idx is not None:
        y, yf, clip, pred = y[idx], yf[idx], clip[idx], pred[idx]
    tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
    out = {"F1": 2 * tp / (2 * tp + fp + fn) if tp else 0.0,
           "precision": tp / (tp + fp) if tp + fp else 0.0,
           "recall": tp / (tp + fn) if tp + fn else 0.0}
    for name, mask in (("월담 탐지율", y == 1), ("걷기 오알림율", yf == WALK), ("당기기 오알림율", yf == PULL)):
        hit = defaultdict(bool)
        for c_, p_ in zip(clip[mask], pred[mask]):
            hit[c_] |= bool(p_)
        out[name] = float(np.mean(list(hit.values()))) if hit else float("nan")
    return out


def evaluate(parts, th, n_boot, seed=0):
    """parts: [(t, probs)] — 여러 fold를 합쳐 평가할 수 있게 리스트. group 이름 앞에 fold 번호를 붙여 섞이지 않게."""
    y = np.concatenate([t["y"].astype(int) for t, _ in parts])
    yf = np.concatenate([t["y_fine"] for t, _ in parts])
    clip = np.concatenate([np.char.add(f"{i}:", t["clip"].astype(str)) for i, (t, _) in enumerate(parts)])
    group = np.concatenate([np.char.add(f"{i}:", t["group"].astype(str)) for i, (t, _) in enumerate(parts)])
    seeds = sorted(set.intersection(*[set(p) for _, p in parts]))
    preds = {s: np.concatenate([(p[s] >= th).astype(int) for _, p in parts]) for s in seeds}

    point = {k: float(np.mean([metrics(y, yf, clip, preds[s])[k] for s in seeds])) for k in metrics(y, yf, clip, preds[seeds[0]])}
    groups = np.unique(group)
    gidx = {g: np.where(group == g)[0] for g in groups}
    rng = np.random.RandomState(seed)
    boot = defaultdict(list)
    for _ in range(n_boot):
        pick = rng.choice(groups, len(groups), replace=True)
        idx = np.concatenate([gidx[g] for g in pick])
        # 같은 장면이 두 번 뽑히면 다른 클립으로 세도록 뽑힌 순번을 붙임
        bclip = np.concatenate([np.char.add(clip[gidx[g]], f"#{j}") for j, g in enumerate(pick)])
        ms = [metrics(y[idx], yf[idx], bclip, preds[s][idx]) for s in seeds]
        for k in ms[0]:
            boot[k].append(np.nanmean([m[k] for m in ms]))
    ci = {k: [float(np.nanpercentile(v, 2.5)), float(np.nanpercentile(v, 97.5))] for k, v in boot.items()}

    def n_clips(mask):
        return int(len(np.unique(clip[mask])))

    def n_groups(mask):
        return int(len(np.unique(group[mask])))

    counts = {"월담": {"구간": int((y == 1).sum()), "클립": n_clips(y == 1), "장면": n_groups(y == 1)},
              "걷기": {"구간": int((yf == WALK).sum()), "클립": n_clips(yf == WALK), "장면": n_groups(yf == WALK)},
              "당기기": {"구간": int((yf == PULL).sum()), "클립": n_clips(yf == PULL), "장면": n_groups(yf == PULL)},
              "부트스트랩 단위(장면)": int(len(groups)), "seed": seeds}
    return {"값(seed 평균)": point, "95% 신뢰구간": ci, "테스트 규모": counts}


def fmt(res, title):
    lines = [f"[{title}]"]
    c = res["테스트 규모"]
    lines.append(f"  테스트 규모: 월담 {c['월담']['장면']}장면·{c['월담']['클립']}클립·{c['월담']['구간']}구간 / "
                 f"걷기 {c['걷기']['장면']}장면·{c['걷기']['클립']}클립·{c['걷기']['구간']}구간 / "
                 f"당기기 {c['당기기']['장면']}장면·{c['당기기']['클립']}클립·{c['당기기']['구간']}구간 (seed {c['seed']})")
    for k, v in res["값(seed 평균)"].items():
        lo, hi = res["95% 신뢰구간"][k]
        lines.append(f"  {k}: {v:.3f}  (95% CI {lo:.3f} ~ {hi:.3f})")
    return "\n".join(lines)


def main():
    ap = argparse.ArgumentParser(description="AI-14 장면 단위 평가 + 부트스트랩 신뢰구간")
    ap.add_argument("--climb", required=True, help="월담 npz 폴더 (train_climb와 같은 것)")
    ap.add_argument("--runs", nargs="+", required=True, help="train_climb 실행 폴더 (best_seed*.pt, report.json)")
    ap.add_argument("--exclude-clips", nargs="*", default=None, help="지정하면 report.json의 제외 목록 대신 사용")
    ap.add_argument("--th", type=float, default=None, help="월담 판정 임계값 (기본: 실행 때 값)")
    ap.add_argument("--n-boot", type=int, default=2000)
    ap.add_argument("--out", default="runs_climb/scenes_combined")
    args = ap.parse_args()
    device = "cuda" if torch.cuda.is_available() else "cpu"

    parts, texts, allres = [], [], {}
    for rd in args.runs:
        rep = json.load(open(os.path.join(rd, "report.json"), encoding="utf-8"))
        ra = dict(rep["args"])
        if args.exclude_clips is not None:
            ra["exclude_clips"] = args.exclude_clips
        th = args.th if args.th is not None else ra.get("th", 0.5)
        t = load_test(args.climb, ra, rep["test_place"])
        probs = run_probs(rd, t, ra, device)
        res = evaluate([(t, probs)], th, args.n_boot)
        res["실행"] = {"폴더": os.path.basename(os.path.normpath(rd)), "모드": ra["mode"], "테스트 장소": rep["test_place"],
                     "임계값": th, "필터 후 테스트에 남는 구간 비율": round(float((~t["filtered_out"]).mean()), 3)}
        title = f"{ra['mode']} / 테스트 {rep['test_place']} / 필터 없는 테스트"
        txt = fmt(res, title)
        print(txt)
        with open(os.path.join(rd, "scenes.json"), "w", encoding="utf-8") as fp:
            json.dump(res, fp, ensure_ascii=False, indent=2)
        with open(os.path.join(rd, "scenes.txt"), "w", encoding="utf-8") as fp:
            fp.write(txt)
        parts.append((t, probs, ra["mode"], th))
        texts.append(txt)
        allres[res["실행"]["폴더"]] = res

    for mode in sorted({m for _, _, m, _ in parts}):
        same = [(t, p, th) for t, p, m, th in parts if m == mode]
        if len(same) < 2:
            continue
        res = evaluate([(t, p) for t, p, _ in same], same[0][2], args.n_boot)
        title = f"{mode} / fold {len(same)}개 합침 / 필터 없는 테스트"
        txt = fmt(res, title)
        print(txt)
        texts.append(txt)
        allres[f"합침_{mode}"] = res
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, "scenes.json"), "w", encoding="utf-8") as fp:
        json.dump(allres, fp, ensure_ascii=False, indent=2)
    with open(os.path.join(args.out, "scenes.txt"), "w", encoding="utf-8") as fp:
        fp.write("\n\n".join(texts))
    print("저장:", os.path.abspath(args.out))


if __name__ == "__main__":
    main()
