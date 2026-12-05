"""AI-17: COM-8 포즈 + 두 명 판정 결과 → 문 앞 학습 데이터와 같은 형식의 npz

입력
  --poses    inference/pipeline.py --no-model 이 만든 poses/<영상>.npz
             (도어락 16번째 점은 door_check/door_click.py --set com8 apply 로 채운 폴더를 넣는다)
  --labels   merge_judgments.py 의 labels_train.csv (학습에 쓰는 클립의 A 구간만 들어 있음)
  --exclude  학습·평가 모두에서 뺄 클립 (com8_exclude.csv, video 열)

처리
  1) 포즈 프레임(15fps, 원본 프레임 번호 frame)마다 A 구간으로 라벨: normal → 0(정상), intrusion_attempt → 2(침입 시도),
     구간 밖 → -1 (구간에 안 쓰임)
  2) prepare_door_dataset.interpolate / make_windows 를 그대로 써서 48프레임 구간·정규화 (문 앞 데이터와 같은 설정)
  3) 클립당 구간 수 상한(--max-per-clip): 긴 클립(P5·H4 침입 40~70초)이 한 문·한 연기자로 몰리지 않게
     구간을 고르게 솎는다
  4) --holdout 문은 test.npz 로 따로 (문 하나를 통째로 빼는 평가), 나머지는 train.npz

  --merge-door <문 앞 npz 폴더> 를 주면, 그 폴더의 train/val/test 에 COM-8 train 을 더한 폴더를 --out 에 만든다.
  train_climb_final.py --door <그 폴더> 로 바로 학습할 수 있다 (load_split_dir 이 세 파일을 모두 읽음).

사용법 (레포 루트에서)
  python ai/tools/build_com8.py --poses C:/p_project/ai6_com8_doorfix/poses --labels labels_train.csv \\
      --exclude com8_exclude.csv --out runs/com8data [--holdout H3] [--merge-door data_door_yolo]

  주의: Windows 에서는 폴더 이름을 com8 로 하면 안 된다 (COM1~9 는 장치 예약어라 만들 수도 열 수도 없음)
"""
import argparse
import csv
import json
import os
import shutil
import sys
from collections import Counter, defaultdict

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "baseline"))
sys.path.insert(0, os.path.join(HERE, "..", "labeling"))

from prepare_door_dataset import FINE_NAMES, interpolate, make_windows  # noqa: E402
from merge_judgments import parse_name  # noqa: E402

ACTION = {"normal": 0, "intrusion_attempt": 2}
KEYS = ("X", "y", "y_fine", "clip", "group", "day_night", "place", "start")
FINE = list(FINE_NAMES)  # 문 앞 데이터의 y_fine 인덱스 (meta.json fine_classes 와 같은 순서)


def fine_index(scene):
    """COM-8 장면 → 문 앞 세부 코드 인덱스. N1~N9 → N(정상), I1-A17 → A17"""
    code = scene.split("-")[-1] if scene.startswith("I") else "N"
    if code not in FINE:
        sys.exit(f"세부 코드를 모르는 장면이에요: {scene}")
    return FINE.index(code)


def read_labels(path):
    segs = defaultdict(list)
    with open(path, newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            if r["action"] not in ACTION:
                continue
            segs[os.path.splitext(os.path.basename(r["video"]))[0]].append(
                (int(float(r["start_frame"])), int(float(r["end_frame"])), ACTION[r["action"]]))
    return segs


def read_exclude(path):
    if not path:
        return set()
    with open(path, newline="", encoding="utf-8-sig") as f:
        return {os.path.splitext(os.path.basename(r["video"]))[0] for r in csv.DictReader(f)}


def frame_labels(frames, segs):
    """원본 프레임 번호 → 라벨. 겹치는 구간이 다른 라벨이면 -1"""
    lab = np.full(len(frames), -1, dtype=np.int64)
    conflict = np.zeros(len(frames), dtype=bool)
    for s, e, c in segs:
        m = (frames >= s) & (frames <= e)
        conflict |= m & (lab >= 0) & (lab != c)
        lab[m] = c
    lab[conflict] = -1
    return lab


def thin(items, k):
    """고르게 k개만 남김 (k<=0 이면 그대로)"""
    if k <= 0 or len(items) <= k:
        return items
    idx = np.unique(np.linspace(0, len(items) - 1, k).round().astype(int))
    return [items[i] for i in idx]


def clip_windows(kp, frames, segs, win, stride, purity, max_gap, max_per_clip):
    coarse = frame_labels(frames, segs)
    if (coarse >= 0).sum() < win:
        return [], 0
    kp_i, conf = interpolate(kp.astype(np.float64), max_gap)
    fine = np.array([""] * len(coarse), dtype=object)
    res = make_windows(kp_i, conf, coarse, fine, win, stride, purity)
    return thin(res, max_per_clip), res


def build(args):
    holdout = args.holdout.strip().upper()  # parse_name 은 문 ID 를 대문자로 돌려줌
    segs = read_labels(args.labels)
    excl = read_exclude(args.exclude)
    out = {"train": defaultdict(list), "test": defaultdict(list)}
    stat = {"clips": Counter(), "windows": Counter(), "before_cap": Counter(), "skipped": [], "excluded": [],
            "clips_doors": []}
    for name in sorted(segs):
        if name in excl:
            stat["excluded"].append(name)
            continue
        p = os.path.join(args.poses, name + ".npz")
        if not os.path.exists(p):
            stat["skipped"].append(f"{name}: 포즈 없음")
            continue
        d = np.load(p)
        kp = d["kp"]
        if np.isnan(kp[:, 15]).all() and not args.allow_no_door:
            sys.exit(f"도어락 점이 비어 있어요: {p}\n  door_click.py --set com8 apply 로 채운 폴더를 --poses 로 주세요 "
                     f"(일부러 비운 거면 --allow-no-door)")
        door, scene, light = parse_name(name + ".mp4")
        stat["clips_doors"].append(door)
        wins, all_wins = clip_windows(kp, d["frame"], segs[name], args.win, args.stride, args.purity, args.max_gap,
                                   args.max_per_clip)
        if not wins:
            stat["skipped"].append(f"{name}: 구간 0개")
            continue
        split = "test" if door == holdout else "train"
        o = out[split]
        for s, x, c, _ in wins:
            # 침입 클립 안의 정상 구간은 세부 코드도 N (클립 장면 이름을 그대로 쓰지 않음)
            o["X"].append(x); o["y"].append(c); o["y_fine"].append(FINE.index("N") if c == 0 else fine_index(scene))
            o["clip"].append(name); o["group"].append(f"COM8-{door}"); o["day_night"].append(light)
            o["place"].append(door); o["start"].append(int(s))
        # 클립은 침입 구간이 하나라도 있으면 침입, 구간은 각자 라벨대로 센다
        name_of = {0: "정상", 2: "침입 시도"}
        stat["clips"][f"{door}:{name_of[2 if any(w[2] == 2 for w in wins) else 0]}"] += 1
        for w in wins:
            stat["windows"][f"{door}:{name_of[w[2]]}"] += 1
        for w in all_wins:
            stat["before_cap"][f"{door}:{name_of[w[2]]}"] += 1
    if holdout and not out["test"]["X"]:
        sys.exit(f"--holdout {args.holdout}: 그 문 ID 의 클립이 없어요 (있는 문: {sorted(set(stat['clips_doors']))})")
    os.makedirs(args.out, exist_ok=True)
    written = {}
    for split, o in out.items():
        if not o["X"]:
            continue
        arr = {k: (np.stack(o[k]) if k == "X" else np.array(o[k])) for k in KEYS}
        np.savez_compressed(os.path.join(args.out, f"com8_{split}.npz"), **arr)
        written[split] = {"windows": len(o["y"]), "classes": dict(Counter(int(v) for v in o["y"]))}
    meta = {"args": {k: v for k, v in vars(args).items() if not k.startswith("_")}, "written": written,
            "clips": dict(stat["clips"]), "windows": dict(stat["windows"]), "windows_before_cap": dict(stat["before_cap"]),
            "excluded": stat["excluded"], "skipped": stat["skipped"]}
    if args.merge_door:
        meta["merged_into"] = merge_door(args.merge_door, os.path.join(args.out, "com8_train.npz"),
                                         os.path.join(args.out, "door_plus_com8"))
    with open(os.path.join(args.out, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False, indent=2)
    return meta


def merge_door(door_dir, com8_train, out_dir):
    """문 앞 폴더의 train/val/test 를 복사하고 train 에 COM-8 train 을 붙인다"""
    os.makedirs(out_dir, exist_ok=True)
    for s in ("val", "test"):
        src = os.path.join(door_dir, f"{s}.npz")
        if os.path.exists(src):
            shutil.copy2(src, os.path.join(out_dir, f"{s}.npz"))
    base = dict(np.load(os.path.join(door_dir, "train.npz"), allow_pickle=False))
    if os.path.exists(com8_train):
        add = dict(np.load(com8_train, allow_pickle=False))
        missing = [k for k in base if k not in add]
        if missing:
            sys.exit(f"문 앞 train.npz 의 키가 COM-8 에 없어요: {missing}")
        # 숫자는 문 앞 dtype 에 맞추고, 글자는 그대로 (astype 하면 긴 클립 이름이 잘림)
        base = {k: np.concatenate([base[k], add[k].astype(base[k].dtype) if base[k].dtype.kind in "fiub" else add[k]])
                for k in base}
    np.savez_compressed(os.path.join(out_dir, "train.npz"), **base)
    return {"folder": out_dir, "train_windows": int(len(base["y"]))}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--poses", required=True)
    ap.add_argument("--labels", required=True)
    ap.add_argument("--exclude", default="")
    ap.add_argument("--out", required=True)
    ap.add_argument("--holdout", default="", help="test 로 뺄 문 ID (예: H3). 비우면 전부 train")
    ap.add_argument("--merge-door", default="", help="문 앞 npz 폴더 (train/val/test.npz)")
    ap.add_argument("--win", type=int, default=48)
    ap.add_argument("--stride", type=int, default=16)
    ap.add_argument("--purity", type=float, default=0.8)
    ap.add_argument("--max-gap", type=int, default=8)
    ap.add_argument("--max-per-clip", type=int, default=12, help="클립당 구간 상한 (0이면 상한 없음)")
    ap.add_argument("--allow-no-door", action="store_true")
    meta = build(ap.parse_args())
    print(json.dumps({k: meta[k] for k in ("written", "clips", "windows", "windows_before_cap")}, ensure_ascii=False, indent=1))
    if meta["skipped"]:
        print("건너뜀:", *meta["skipped"], sep="\n  ")


if __name__ == "__main__":
    main()
