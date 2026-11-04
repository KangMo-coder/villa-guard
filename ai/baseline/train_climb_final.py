"""AI-14 최종 모델: 월담 네 장소 + 문 앞 데이터 전체로 통합 4클래스 모델 1개 학습 (AI-6 파이프라인용, #65 11/3 요청)

train_climb.py와 같은 전처리·증강·가중치를 쓰되, 테스트·val 없이 전부 학습하고 에폭은 고정한다.
에폭 = fold별 실행의 seed별 best_epoch 중앙값 (--epochs-from으로 report.json에서 읽음, 또는 --epochs로 직접)

사용법 (ai/baseline 폴더에서):
  python train_climb_final.py --climb <월담 npz 폴더> --door <문 앞 npz 폴더> --exclude-clips exclude_clips.csv \
      --epochs-from runs_climb/<통합 Fold1 폴더> runs_climb/<통합 Fold2 폴더> --seed 0
결과: runs_climb/<시각>_final_unified/ final_unified_seed0.pt, final_report.json, MODEL_SPEC.md
"""
import argparse
import json
import os
import time
from collections import Counter

import numpy as np
import torch
import torch.nn as nn

from train_baseline import GRUClassifier, augment, load
from train_climb import CLIMB_FINE, apply_filters, drop_doorlock, drop_legs, load_split_dir, read_exclude, subset

CLASSES = ["정상", "전조", "침입 시도", "월담"]


def main():
    ap = argparse.ArgumentParser(description="AI-14 최종 통합 모델 (전체 데이터, 고정 에폭)")
    ap.add_argument("--climb", required=True)
    ap.add_argument("--door", required=True)
    ap.add_argument("--exclude-clips", nargs="*", default=[])
    ap.add_argument("--epochs-from", nargs="*", default=[], help="train_climb 실행 폴더들 (report.json의 best_epoch 중앙값 사용)")
    ap.add_argument("--epochs", type=int, default=0, help="직접 지정 (--epochs-from보다 우선)")
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--empty-thr", type=float, default=0.2)
    ap.add_argument("--leg-drop", type=float, default=0.5)
    ap.add_argument("--doorlock-drop", type=float, default=0.5)
    ap.add_argument("--bs", type=int, default=256)
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--hidden", type=int, default=128)
    ap.add_argument("--out", default="runs_climb")
    args = ap.parse_args()
    device = "cuda" if torch.cuda.is_available() else "cpu"

    best_epochs = []
    for rd in args.epochs_from:
        rep = json.load(open(os.path.join(rd, "report.json"), encoding="utf-8"))
        if rep["args"]["mode"] != "unified":
            raise SystemExit(f"통합 모델 실행 폴더만 넣어 주세요: {rd}")
        best_epochs += [r["best_epoch"] for r in rep["seed별"]]
    epochs = args.epochs or (int(round(float(np.median(best_epochs)))) if best_epochs else 0)
    if not epochs:
        raise SystemExit("--epochs 또는 --epochs-from이 필요합니다")
    print(f"device: {device} | 에폭 {epochs} (fold별 best_epoch {best_epochs})")

    log = {"args": vars(args), "best_epochs_from_folds": best_epochs, "epochs": epochs, "필터": {}}
    c = load_split_dir(args.climb)
    excl = read_exclude(args.exclude_clips)
    if excl:
        m = np.array([(cl in excl) or (os.path.splitext(cl)[0] in excl) for cl in c["clip"]])
        log["제외 클립"] = sorted(set(c["clip"][m].tolist()))
        c = subset(c, ~m)
    c = apply_filters(c, "월담", [CLIMB_FINE[f] for f in c["y_fine"]], log["필터"], args.empty_thr)
    door = load_split_dir(args.door)  # 문 앞 train/val/test 전부
    door = apply_filters(door, "문 앞", [CLASSES[v] for v in door["y"]], log["필터"], args.empty_thr)

    X = np.concatenate([door["X"], c["X"]]).astype(np.float32)
    y = np.concatenate([door["y"].astype(int), np.where(c["y"] == 1, 3, 0)])
    is_door = np.concatenate([np.ones(len(door["y"]), bool), np.zeros(len(c["y"]), bool)])
    wkey = np.concatenate([[f"문앞:{CLASSES[v]}" for v in door["y"]], [CLIMB_FINE[f] for f in c["y_fine"]]])
    cnt = Counter(wkey.tolist())
    w = np.array([len(wkey) / (len(cnt) * cnt[k]) for k in wkey], np.float32)
    log["학습 구간"] = {"문 앞": dict(Counter(CLASSES[v] for v in door["y"])),
                     "월담": {f"{p}/{CLIMB_FINE[f]}": int(n) for (p, f), n in sorted(Counter(zip(c["place"], c["y_fine"].tolist())).items())}}
    log["가중치(세부 클래스)"] = {k: round(len(wkey) / (len(cnt) * n), 3) for k, n in sorted(cnt.items())}
    print("학습 구간:", log["학습 구간"])

    torch.manual_seed(args.seed)
    np.random.seed(args.seed)
    model = GRUClassifier(n_joints=X.shape[2], n_ch=X.shape[3], hidden=args.hidden, n_cls=4).to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)
    lossf = nn.CrossEntropyLoss(reduction="none")
    Xt, yt, wt, dt = torch.from_numpy(X), torch.from_numpy(y), torch.from_numpy(w), torch.from_numpy(is_door)
    hist, t0 = [], time.time()
    for ep in range(1, epochs + 1):
        model.train()
        perm = torch.randperm(len(Xt))
        tot = 0.0
        for i in range(0, len(perm), args.bs):
            b = perm[i:i + args.bs]
            xb = drop_doorlock(drop_legs(augment(Xt[b]), args.leg_drop), dt[b], args.doorlock_drop)
            out = model(xb.to(device))
            wb = wt[b].to(device)
            loss = (lossf(out, yt[b].to(device)) * wb).sum() / wb.sum()
            opt.zero_grad(); loss.backward(); nn.utils.clip_grad_norm_(model.parameters(), 1.0); opt.step()
            tot += loss.item() * len(b)
        sched.step()
        hist.append(round(tot / len(Xt), 4))
        print(f"  epoch {ep:2d}  loss {tot / len(Xt):.4f}")

    run_dir = os.path.join(args.out, f"{time.strftime('%Y%m%d_%H%M%S')}_final_unified")
    os.makedirs(run_dir, exist_ok=True)
    ckpt = os.path.join(run_dir, f"final_unified_seed{args.seed}.pt")
    torch.save({"model": model.state_dict(),
                "config": {"n_joints": int(X.shape[2]), "n_ch": int(X.shape[3]), "hidden": args.hidden, "n_cls": 4,
                           "classes": CLASSES, "win": int(X.shape[1]), "fps": 15}}, ckpt)
    log["loss"] = hist
    log["학습 시간(분)"] = round((time.time() - t0) / 60, 1)
    with open(os.path.join(run_dir, "final_report.json"), "w", encoding="utf-8") as fp:
        json.dump(log, fp, ensure_ascii=False, indent=2)
    spec_src = os.path.join(os.path.dirname(os.path.abspath(__file__)), "climb_model_spec.md")
    if os.path.exists(spec_src):
        with open(spec_src, encoding="utf-8") as fi, open(os.path.join(run_dir, "MODEL_SPEC.md"), "w", encoding="utf-8") as fo:
            fo.write(fi.read())
    print("저장:", os.path.abspath(run_dir))


if __name__ == "__main__":
    main()
