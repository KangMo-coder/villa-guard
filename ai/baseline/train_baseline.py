"""문 앞 침입 시도 감지 베이스라인 (스켈레톤 시퀀스 → GRU)

사용법:
  python train_baseline.py --data data_door --epochs 20

과제: 짧은 구간(약 3초)을 정상 / 전조 / 침입 시도 3클래스로 분류
평가:
  1) 구간 단위: 클래스별 정밀도·재현율·F1, macro-F1, 혼동행렬, 침입 시도 PR-AUC, 주간/야간 분리
  2) 클립 단위 경보 시뮬레이션: '침입 시도 확률 ≥ 임계값이 K구간 연속'일 때 경보
     → 탐지율, 침입 시작 후 경보까지 걸린 시간, 정상 구간 오경보 수
결과: runs/<시각>/best.pt, report.json, report.txt
"""
import argparse
import json
import os
import time

import numpy as np
import torch
import torch.nn as nn

CLASSES = ["정상", "전조", "침입 시도"]
FLIP_PAIRS = [(2, 5), (3, 6), (4, 7), (9, 12), (10, 13), (11, 14)]


def load(path):
    d = np.load(path, allow_pickle=False)
    return {k: d[k] for k in d.files}


class GRUClassifier(nn.Module):
    def __init__(self, n_joints=16, n_ch=3, hidden=128, n_cls=3, dropout=0.3):
        super().__init__()
        self.inp = nn.Sequential(nn.Linear(n_joints * n_ch, hidden), nn.ReLU(), nn.Dropout(dropout))
        self.gru = nn.GRU(hidden, hidden, num_layers=2, batch_first=True, bidirectional=True, dropout=dropout)
        self.head = nn.Sequential(nn.Linear(hidden * 4, hidden), nn.ReLU(), nn.Dropout(dropout), nn.Linear(hidden, n_cls))

    def forward(self, x):  # x: (B, T, V, C)
        b, t = x.shape[:2]
        h, _ = self.gru(self.inp(x.reshape(b, t, -1)))
        return self.head(torch.cat([h.mean(1), h.max(1).values], dim=-1))


def augment(x):
    """좌우 반전, 크기 변화, 잡음, 관절 무작위 누락(손목 결측 대비)."""
    x = x.clone()
    b = x.shape[0]
    flip = torch.rand(b) < 0.5
    if flip.any():
        xf = x[flip]
        xf[..., 0] = -xf[..., 0]
        for a, c in FLIP_PAIRS:
            xf[:, :, [a, c]] = xf[:, :, [c, a]]
        x[flip] = xf
    scale = 1 + 0.1 * torch.randn(b, 1, 1, 1)
    x[..., :2] = x[..., :2] * scale + 0.02 * torch.randn_like(x[..., :2])
    drop = (torch.rand(b, 1, x.shape[2]) < 0.1).expand(-1, x.shape[1], -1)
    x[..., 0][drop] = 0
    x[..., 1][drop] = 0
    x[..., 2][drop] = 0
    return x


def predict(model, X, device, bs=1024):
    model.eval()
    out = []
    with torch.no_grad():
        for i in range(0, len(X), bs):
            xb = torch.from_numpy(X[i:i + bs].astype(np.float32)).to(device)
            out.append(torch.softmax(model(xb), -1).cpu().numpy())
    return np.concatenate(out)


def metrics(y, prob):
    pred = prob.argmax(1)
    k = len(CLASSES)
    cm = np.zeros((k, k), dtype=int)
    for t, p in zip(y, pred):
        cm[t, p] += 1
    per = {}
    for c in range(k):
        tp = cm[c, c]
        prec = tp / cm[:, c].sum() if cm[:, c].sum() else 0.0
        rec = tp / cm[c].sum() if cm[c].sum() else 0.0
        f1 = 2 * prec * rec / (prec + rec) if prec + rec else 0.0
        per[CLASSES[c]] = {"precision": round(prec, 3), "recall": round(rec, 3), "f1": round(f1, 3), "n": int(cm[c].sum())}
    return {"accuracy": round(float((pred == y).mean()), 3),
            "macro_f1": round(float(np.mean([v["f1"] for v in per.values()])), 3),
            "pr_auc_침입시도": round(pr_auc((y == 2).astype(int), prob[:, 2]), 3),
            "per_class": per, "confusion(행=정답,열=예측)": cm.tolist()}


def pr_auc(y, s):
    if y.sum() == 0:
        return float("nan")
    order = np.argsort(-s)
    y = y[order]
    tp = np.cumsum(y)
    prec = tp / np.arange(1, len(y) + 1)
    return float((prec * y).sum() / y.sum())  # average precision


def alarm_sim(d, prob, th, k, fps=29.97):
    """클립별로 시간순 구간을 보며 '침입 시도 확률 ≥ th'가 k구간 연속이면 경보."""
    res = {"클립 수": 0, "탐지된 클립": 0, "경보 지연(초)": [], "정상 구간 오경보": 0, "정상 구간 시간(분)": 0.0}
    for clip in np.unique(d["clip"]):
        idx = np.where(d["clip"] == clip)[0]
        idx = idx[np.argsort(d["start"][idx])]
        ys, ps, st = d["y"][idx], prob[idx, 2], d["start"][idx]
        if not (ys == 2).any():
            continue
        res["클립 수"] += 1
        step = np.median(np.diff(st)) if len(st) > 1 else 32
        res["정상 구간 시간(분)"] += float((ys == 0).sum() * step / fps / 60)
        run, fired = 0, False
        act_start = st[ys == 2].min()
        for y_i, p_i, s_i in zip(ys, ps, st):
            run = run + 1 if p_i >= th else 0
            if run >= k:
                if y_i == 0:
                    res["정상 구간 오경보"] += 1
                    run = 0
                elif y_i == 2 and not fired:
                    fired = True
                    res["경보 지연(초)"].append(float((s_i - act_start) / fps))
        res["탐지된 클립"] += int(fired)
    delays = res.pop("경보 지연(초)")
    res["탐지율"] = round(res["탐지된 클립"] / res["클립 수"], 3) if res["클립 수"] else None
    res["경보 지연 중앙값(초)"] = round(float(np.median(delays)), 1) if delays else None
    res["정상 구간 시간(분)"] = round(res["정상 구간 시간(분)"], 1)
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="data_door")
    ap.add_argument("--epochs", type=int, default=20)
    ap.add_argument("--bs", type=int, default=256)
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--hidden", type=int, default=128)
    ap.add_argument("--alarm-th", type=float, default=0.7)
    ap.add_argument("--alarm-k", type=int, default=5, help="연속 구간 수 (구간 간격 약 1초)")
    ap.add_argument("--seed", type=int, default=0)
    args = ap.parse_args()
    torch.manual_seed(args.seed)
    np.random.seed(args.seed)
    device = "cuda" if torch.cuda.is_available() else "cpu"
    print("device:", device)

    tr, va, te = (load(os.path.join(args.data, f"{s}.npz")) for s in ("train", "val", "test"))
    counts = np.bincount(tr["y"], minlength=3)
    weight = torch.tensor(counts.sum() / (3 * np.maximum(counts, 1)), dtype=torch.float32, device=device)
    print("train 클래스별 구간 수:", counts.tolist())

    model = GRUClassifier(n_joints=tr["X"].shape[2], n_ch=tr["X"].shape[3], hidden=args.hidden).to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=args.epochs)
    lossf = nn.CrossEntropyLoss(weight=weight)
    run_dir = os.path.join("runs", time.strftime("%Y%m%d_%H%M%S"))
    os.makedirs(run_dir, exist_ok=True)

    Xtr = torch.from_numpy(tr["X"].astype(np.float32))
    ytr = torch.from_numpy(tr["y"].astype(np.int64))
    best_f1, history = -1, []
    t_start = time.time()
    for ep in range(1, args.epochs + 1):
        t_ep = time.time()
        model.train()
        perm = torch.randperm(len(Xtr))
        tot = 0.0
        for i in range(0, len(perm), args.bs):
            b = perm[i:i + args.bs]
            xb, yb = augment(Xtr[b]).to(device), ytr[b].to(device)
            loss = lossf(model(xb), yb)
            opt.zero_grad()
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            tot += loss.item() * len(b)
        sched.step()
        m = metrics(va["y"], predict(model, va["X"], device))
        sec = time.time() - t_ep
        history.append({"epoch": ep, "loss": round(tot / len(Xtr), 4), "val_macro_f1": m["macro_f1"], "sec": round(sec, 1)})
        print(f"epoch {ep:2d}  loss {tot / len(Xtr):.4f}  val macro-F1 {m['macro_f1']:.3f}  val PR-AUC(침입) {m['pr_auc_침입시도']:.3f}  ({sec:.0f}초)")
        if m["macro_f1"] > best_f1:
            best_f1 = m["macro_f1"]
            torch.save({"model": model.state_dict(), "args": vars(args)}, os.path.join(run_dir, "best.pt"))

    train_min = (time.time() - t_start) / 60
    model.load_state_dict(torch.load(os.path.join(run_dir, "best.pt"), map_location=device)["model"])
    t_inf = time.time()
    prob = predict(model, te["X"], device)
    ms_per_win = (time.time() - t_inf) * 1000 / len(te["X"])
    n_params = sum(p.numel() for p in model.parameters())
    speed = {"device": device, "학습 시간(분)": round(train_min, 1), "구간당 추론(ms, 배치 1024)": round(ms_per_win, 3), "파라미터 수": n_params}
    report = {"args": vars(args), "history": history, "speed": speed, "test": metrics(te["y"], prob)}
    for dn in np.unique(te["day_night"]):
        mask = te["day_night"] == dn
        report[f"test_{dn}"] = metrics(te["y"][mask], prob[mask])
    report["test_경보_시뮬레이션"] = alarm_sim(te, prob, args.alarm_th, args.alarm_k)
    with open(os.path.join(run_dir, "report.json"), "w", encoding="utf-8") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=2)
    t = report["test"]
    lines = [f"[test] accuracy {t['accuracy']}  macro-F1 {t['macro_f1']}  PR-AUC(침입 시도) {t['pr_auc_침입시도']}"]
    for c, v in t["per_class"].items():
        lines.append(f"  {c}: P {v['precision']} R {v['recall']} F1 {v['f1']} (n={v['n']})")
    lines.append(f"  혼동행렬(행=정답 정상/전조/침입, 열=예측): {t['confusion(행=정답,열=예측)']}")
    for dn in np.unique(te["day_night"]):
        lines.append(f"[test {dn}] macro-F1 {report[f'test_{dn}']['macro_f1']}")
    lines.append(f"[경보 시뮬레이션 th={args.alarm_th}, k={args.alarm_k}] {report['test_경보_시뮬레이션']}")
    lines.append(f"[속도] {speed}")
    with open(os.path.join(run_dir, "report.txt"), "w", encoding="utf-8") as fp:
        fp.write("\n".join(lines))
    print("\n".join(lines))
    print("저장:", os.path.abspath(run_dir))


if __name__ == "__main__":
    main()
