"""학습된 모델로 경보 규칙을 이벤트 단위로 다시 평가 (재학습 불필요)

사용법:
  python eval_alarm.py --run runs/<시각>                 # test, 확률 ≥ 0.7이 5구간 연속이면 경보
  python eval_alarm.py --run runs/<시각> --th 0.8 --k 3  # 규칙 바꿔서 평가
  python eval_alarm.py --run runs/<시각> --sweep         # val에서 임계값·연속 구간 수 조합 비교 (AI-5 예비)

train_baseline.py의 경보 시뮬레이션과 다른 점:
  - 연속 구간이 끊기기 전까지는 하나의 경보 이벤트로 셈 (침입 시도 중 울린 경보가 직후 정상 구간까지
    이어져도 오경보로 세지 않음)
  - 경보 후 쿨다운(기본 60초) 동안은 새 이벤트를 만들지 않음 (공통 규약의 60초 중복 방지와 같음)
  - 전조 단계에서 먼저 울린 경보는 '조기 경보'로 따로 셈 (지연이 음수)
  - 경보 시각을 구간 '끝'으로 계산 (실시간에서는 3.2초 구간이 다 쌓여야 확률이 나오므로)

출력: 요약 출력 + <run>/events_<split>.csv (경보 이벤트 목록), <run>/missed_<split>.csv (놓친 클립)
"""
import argparse
import csv
import json
import os

import numpy as np
import torch

from train_baseline import GRUClassifier, load, predict

FPS = 29.97
PHASE = {0: "정상", 1: "전조", 2: "침입 시도"}


def simulate(d, prob, th, k, cooldown_s=60.0, fine_names=None, win_frames=96):
    """win_frames: 구간 길이(원본 30fps 프레임 수) = win × fps_step. 경보 시각 = 구간 시작 + win_frames."""
    events, missed = [], []
    n_clip, n_det, delays, normal_min = 0, 0, [], 0.0
    for clip in np.unique(d["clip"]):
        idx = np.where(d["clip"] == clip)[0]
        idx = idx[np.argsort(d["start"][idx])]
        ys, ps, st, yf = d["y"][idx], prob[idx, 2], d["start"][idx], d["y_fine"][idx]
        if not (ys == 2).any():
            continue
        n_clip += 1
        step = np.median(np.diff(st)) if len(st) > 1 else 32
        normal_min += float((ys == 0).sum() * step / FPS / 60)
        act_start, act_end = st[ys == 2].min(), st[ys == 2].max()
        run, active, last_fire, detected, best_run = 0, False, -1e18, False, 0
        for y_i, p_i, s_i in zip(ys, ps, st):
            if p_i >= th:
                run += 1
            else:
                run, active = 0, False
            best_run = max(best_run, run)
            if run >= k and not active:
                active = True
                if s_i - last_fire < cooldown_s * FPS:
                    continue
                last_fire = s_i
                rel = (s_i + win_frames - act_start) / FPS
                if y_i == 0:
                    phase = "정상(침입 전)" if s_i < act_start else "정상(침입 후)"
                else:
                    phase = PHASE[int(y_i)]
                events.append({"clip": str(clip), "time_s": round((s_i + win_frames) / FPS, 1), "phase": phase,
                               "rel_to_action_s": round(rel, 1), "p": round(float(p_i), 3)})
                if y_i in (1, 2) and s_i <= act_end and not detected:
                    detected = True
                    delays.append(rel)
        n_det += int(detected)
        if not detected:
            act_fine = int(np.bincount(yf[ys == 2]).argmax())
            missed.append({"clip": str(clip), "action": fine_names[act_fine] if fine_names else act_fine,
                           "max_p_in_action": round(float(ps[ys == 2].max()), 3), "longest_run": best_run})
    fp = [e for e in events if e["phase"].startswith("정상")]
    summary = {
        "클립 수": n_clip, "탐지된 클립": n_det,
        "탐지율": round(n_det / n_clip, 3) if n_clip else None,
        "경보 지연 중앙값(초)": round(float(np.median(delays)), 1) if delays else None,
        "조기 경보(전조 단계) 클립": int(sum(1 for x in delays if x < 0)),
        "오경보": len(fp),
        "오경보 중 침입 전/후": [sum(e["phase"] == "정상(침입 전)" for e in fp), sum(e["phase"] == "정상(침입 후)" for e in fp)],
        "정상 구간 시간(분)": round(normal_min, 1),
        "시간당 오경보": round(len(fp) / (normal_min / 60), 1) if normal_min else None,
    }
    return summary, events, missed


def write_csv(path, rows):
    if not rows:
        return
    with open(path, "w", newline="", encoding="utf-8-sig") as fp:
        w = csv.DictWriter(fp, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True, help="best.pt가 있는 runs/<시각> 폴더")
    ap.add_argument("--data", default="data_door")
    ap.add_argument("--split", default="test", choices=["val", "test"])
    ap.add_argument("--th", type=float, default=0.7)
    ap.add_argument("--k", type=int, default=5)
    ap.add_argument("--cooldown", type=float, default=60.0, help="경보 후 새 경보를 막는 시간(초)")
    ap.add_argument("--sweep", action="store_true", help="val에서 th·k 조합 비교")
    args = ap.parse_args()

    device = "cuda" if torch.cuda.is_available() else "cpu"
    ckpt = torch.load(os.path.join(args.run, "best.pt"), map_location=device)
    meta_path = os.path.join(args.data, "meta.json")
    fine_names, win_frames = None, 96
    if os.path.exists(meta_path):
        meta = json.load(open(meta_path, encoding="utf-8"))
        fine_names = [f"{c} {meta['fine_names'][c]}" for c in meta["fine_classes"]]
        win_frames = meta["config"]["win"] * meta["config"]["fps_step"]

    split = "val" if args.sweep else args.split
    d = load(os.path.join(args.data, f"{split}.npz"))
    model = GRUClassifier(n_joints=d["X"].shape[2], n_ch=d["X"].shape[3],
                          hidden=ckpt["args"].get("hidden", 128)).to(device)
    model.load_state_dict(ckpt["model"])
    prob = predict(model, d["X"], device)

    if args.sweep:
        print(f"[val 조합 비교, 쿨다운 {args.cooldown:.0f}초]")
        print(" th    k   탐지율  지연중앙값(초)  오경보  시간당 오경보")
        for th in (0.5, 0.6, 0.7, 0.8, 0.9):
            for k in (3, 5, 7):
                s, _, _ = simulate(d, prob, th, k, args.cooldown, fine_names, win_frames)
                print(f" {th:.1f}  {k}   {s['탐지율']:.3f}   {s['경보 지연 중앙값(초)']!s:>8}       {s['오경보']:>4}    {s['시간당 오경보']}")
        return

    summary, events, missed = simulate(d, prob, args.th, args.k, args.cooldown, fine_names, win_frames)
    print(f"[{split} 경보 평가 th={args.th}, k={args.k}, 쿨다운 {args.cooldown:.0f}초]")
    for key, v in summary.items():
        print(f"  {key}: {v}")
    fp = [e for e in events if e["phase"].startswith("정상")]
    if fp:
        print("\n오경보 목록 (침입 시작 기준 몇 초 전(-)/후(+)에 울렸는지)")
        for e in fp:
            print(f"  {e['clip']}  {e['time_s']}초  {e['phase']}  침입 시작 기준 {e['rel_to_action_s']:+.1f}초  p={e['p']}")
    if missed:
        print("\n놓친 클립")
        for m in missed:
            print(f"  {m['clip']}  {m['action']}  침입 구간 최고 확률 {m['max_p_in_action']}  최장 연속 {m['longest_run']}구간")
    write_csv(os.path.join(args.run, f"events_{split}.csv"), events)
    write_csv(os.path.join(args.run, f"missed_{split}.csv"), missed)
    print(f"\n저장: {os.path.join(args.run, f'events_{split}.csv')}, missed_{split}.csv")


if __name__ == "__main__":
    main()
