"""AIHub '주거 및 공용 공간 내 이상행동 영상' 라벨(JSON) → 스켈레톤 학습 데이터(npz)

원본 영상 없이 라벨 zip(TL*.zip, VL*.zip)만으로 학습 데이터를 만든다.

사용법:
  python prepare_door_dataset.py --root "<라벨 zip들이 있는 폴더>" --out data_door

주요 처리:
  1) 주거침입-문(C021) JSON만 읽음 (zip 압축 해제 불필요)
  2) 프레임별 라벨: 정상(0) / 전조(1) / 침입 시도(2) + 세부 코드(A17~A21, SY15~17, SY32)
  3) 30fps → 15fps로 줄이고, 짧은 구간(기본 48프레임 = 약 3.2초)으로 자름
     - 각본(정상→전조→침입 시도) 순서를 모델이 외우지 못하게 클립 전체가 아닌 짧은 구간을 학습
  4) 관절 결측(0,0) 처리: 짧은 공백은 선형 보간, 긴 공백은 0 + 신뢰도 0
  5) 정규화: 구간 내 골반 중심을 원점, 몸통 길이(목-골반)를 1로
  6) 도어락 위치를 16번째 점으로 추가 (손목-도어락 관계를 모델이 볼 수 있게)
  7) 건물 단위로 train/val/test 분할 (같은 건물·같은 장면의 A/B 카메라가 갈라지지 않게)

출력 (--out 폴더):
  train.npz / val.npz / test.npz
    X      : (N, T, 16, 3) float16  [x, y, 신뢰도(1=관측, 0.5=보간, 0=결측)]
    y      : (N,) 정상0 / 전조1 / 침입시도2
    y_fine : (N,) 세부 코드 인덱스 (meta.json의 fine_classes 참고)
    clip, group, day_night, place, start : 구간 메타데이터
  meta.json : 설정, 클래스 이름, 분할별 개수
"""
import argparse
import glob
import json
import os
import random
import zipfile
from collections import Counter, defaultdict

import numpy as np

JOINTS = ["Nose", "Neck", "RShoulder", "RElbow", "RWrist", "LShoulder", "LElbow", "LWrist",
          "MidHip", "RHip", "RKnee", "RAnkle", "LHip", "LKnee", "LAnkle", "DoorLock"]
NECK, MIDHIP = 1, 8
COARSE = {"normal": 0, "symptom": 1, "action": 2}
COARSE_NAMES = ["정상", "전조", "침입 시도"]
FINE_NAMES = {
    "N": "정상", "SY15": "문앞 서성거림", "SY16": "문앞 서있음", "SY17": "문앞 앉아있음", "SY32": "벽에 기대어 있음",
    "A17": "초인종 계속 누름", "A18": "문 오픈 계속 시도", "A19": "문을 발로 계속 참",
    "A20": "문 안쪽 보기 계속 시도", "A21": "문을 오래 두드림",
}


def iter_json(root, code):
    paths = [root] if os.path.isfile(root) else sorted(glob.glob(os.path.join(root, "**", "*"), recursive=True))
    for p in paths:
        if p.lower().endswith(".json") and os.path.basename(p).startswith(code):
            with open(p, "rb") as fp:
                yield p, os.path.basename(p), fp.read()
        elif p.lower().endswith(".zip"):
            with zipfile.ZipFile(p) as z:
                for name in z.namelist():
                    base = os.path.basename(name)
                    if base.lower().endswith(".json") and base.startswith(code):
                        yield os.path.basename(p), base, z.read(name)


def parse_xy(s):
    try:
        x, y = s.split(",")
        x, y = float(x), float(y)
    except (ValueError, AttributeError):
        return np.nan, np.nan
    if x == 0.0 and y == 0.0:
        return np.nan, np.nan
    return x, y


def norm_fine(code):
    if code.startswith("N"):
        return "N"  # N1 / N01 / N0 등 표기 통일
    return code


def load_clip(raw):
    d = json.loads(raw.decode("utf-8-sig"))
    md = d.get("metadata", {})
    items = d.get("file", [])
    item = items[0] if isinstance(items, list) else items
    frames = item.get("frames") or []
    blocks = item.get("videos", {}).get("block_information", [])
    if not frames or not blocks:
        return None
    n = max(int(f["frame_index"]) for f in frames) + 1
    kp = np.full((n, 16, 2), np.nan, dtype=np.float32)
    for f in frames:
        fi = int(f["frame_index"])
        best, best_ext = None, -1.0
        for p in f.get("persons") or []:
            pts = np.array([parse_xy(s) for s in (p.get("keypoints") or [])][:15], dtype=np.float32)
            if pts.shape != (15, 2) or np.all(np.isnan(pts)):
                continue
            ext = np.nanmax(pts[:, 1]) - np.nanmin(pts[:, 1])  # 여러 명이면 가장 큰 사람
            if ext > best_ext:
                best, best_ext = pts, ext
        if best is not None:
            kp[fi, :15] = best
        for o in f.get("objects") or []:
            if o.get("object_name") == "door_lock":
                try:
                    x, y, w, h = [float(v) for v in o["bbox"].split(",")]
                    kp[fi, 15] = (x + w / 2, y + h / 2)
                except (ValueError, KeyError):
                    pass
    coarse = np.full(n, -1, dtype=np.int64)
    fine = np.array([""] * n, dtype=object)
    for b in blocks:
        bt, code = b.get("block_type", ""), norm_fine(b.get("block_detail", ""))
        if bt not in COARSE or code not in FINE_NAMES:
            continue  # 예: 주거침입 폴더에 섞인 A01(아동 방임) 같은 라벨 잡음은 제외
        s, e = int(b["start_frame_index"]), int(b["end_frame_index"])
        coarse[s:e + 1] = COARSE[bt]
        fine[s:e + 1] = code
    return md, kp, coarse, fine


def interpolate(kp, max_gap):
    """관절별로 짧은 결측 구간만 선형 보간. 신뢰도: 1 관측 / 0.5 보간 / 0 결측."""
    t, v, _ = kp.shape
    conf = (~np.isnan(kp[..., 0])).astype(np.float32)
    out = kp.copy()
    idx = np.arange(t)
    for j in range(v):
        obs = ~np.isnan(kp[:, j, 0])
        if obs.sum() < 2:
            continue
        miss = np.where(~obs)[0]
        if len(miss) == 0:
            continue
        # 결측 구간마다 길이 확인
        runs = np.split(miss, np.where(np.diff(miss) != 1)[0] + 1)
        for r in runs:
            if len(r) > max_gap or r[0] == 0 or r[-1] == t - 1:
                continue
            for c in range(2):
                out[r, j, c] = np.interp(r, idx[obs], kp[obs, j, c])
            conf[r, j] = 0.5
    return out, conf


def make_windows(kp, conf, coarse, fine, win, stride, purity):
    t = len(coarse)
    res = []
    for s in range(0, t - win + 1, stride):
        lab = coarse[s:s + win]
        valid = lab[lab >= 0]
        if len(valid) < win * purity:
            continue
        c = Counter(valid.tolist()).most_common(1)[0]
        if c[1] < win * purity:
            continue  # 정상/전조/침입 경계에 걸친 구간은 제외
        seg = kp[s:s + win].copy()
        cf = conf[s:s + win].copy()
        hip, neck = seg[:, MIDHIP], seg[:, NECK]
        if np.isnan(hip).all() or np.isnan(neck).all():
            continue
        center = np.nanmean(hip, axis=0)
        torso = np.linalg.norm(neck - hip, axis=1)
        torso = torso[~np.isnan(torso)]
        if len(torso) == 0 or np.median(torso) < 1e-3:
            continue
        seg = (seg - center) / np.median(torso)
        seg = np.nan_to_num(seg, nan=0.0)
        seg[cf == 0] = 0.0
        x = np.concatenate([seg, cf[..., None]], axis=-1)
        f = Counter([v for v in fine[s:s + win] if v]).most_common(1)
        res.append((s, x.astype(np.float16), c[0], f[0][0] if f else "N"))
    return res


def split_groups(group_place, ratios, seed):
    """장소(P01/P07)별로 건물을 섞어서 train/val/test에 배정 → 분할마다 두 장소가 모두 들어가게."""
    by_place = defaultdict(list)
    for g, pl in sorted(group_place.items()):
        by_place[pl].append(g)
    assign = {}
    rng = random.Random(seed)
    for pl, gs in by_place.items():
        rng.shuffle(gs)
        n = len(gs)
        n_tr = max(1, round(n * ratios[0]))
        n_va = max(1, round(n * ratios[1])) if n >= 3 else 0
        for i, g in enumerate(gs):
            assign[g] = "train" if i < n_tr else ("val" if i < n_tr + n_va else "test")
    return assign


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True, help="라벨 zip(TL*/VL*) 또는 json이 있는 폴더")
    ap.add_argument("--out", default="data_door")
    ap.add_argument("--code", default="C021", help="범죄유형 코드 (C021 = 주거침입-문)")
    ap.add_argument("--fps-step", type=int, default=2, help="2 → 30fps를 15fps로")
    ap.add_argument("--win", type=int, default=48, help="구간 길이(프레임, 줄인 fps 기준)")
    ap.add_argument("--stride", type=int, default=16, help="구간 간격(프레임)")
    ap.add_argument("--purity", type=float, default=0.8, help="구간 내 같은 라벨 비율 최소값")
    ap.add_argument("--max-gap", type=int, default=8, help="보간할 최대 결측 길이(프레임)")
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    clips = []  # (clip, group, place, dn, windows)
    group_place = {}
    skipped = Counter()
    for src, name, raw in iter_json(args.root, args.code):
        try:
            loaded = load_clip(raw)
        except (json.JSONDecodeError, UnicodeDecodeError, KeyError, ValueError):
            skipped["파싱 실패"] += 1
            continue
        if loaded is None:
            skipped["프레임/구간 없음"] += 1
            continue
        md, kp, coarse, fine = loaded
        parts = name.replace(".json", "").split("_")
        place = md.get("place") or (parts[3] if len(parts) > 3 else "?")
        building = parts[4] if len(parts) > 4 else "?"  # 파일명 S## = 건물 번호(B##)
        group = f"{place}_{building}"
        dn = md.get("Day_night", "?")
        st = args.fps_step
        kp, coarse, fine = kp[::st], coarse[::st], fine[::st]
        kp_i, conf = interpolate(kp, args.max_gap)
        wins = make_windows(kp_i, conf, coarse, fine, args.win, args.stride, args.purity)
        if not wins:
            skipped["유효 구간 없음"] += 1
            continue
        clips.append((name, group, place, dn, wins))
        group_place[group] = place
        if len(clips) % 50 == 0:
            print(f"  클립 {len(clips)}개 처리...")

    # 야간 클립이 특정 건물에 몰려 있어서, 분할마다 야간 비율이 전체와 비슷해지는 배정을 고름
    group_night = defaultdict(lambda: [0, 0])
    for _, group, _, dn, wins in clips:
        group_night[group][0] += len(wins) if dn == "night" else 0
        group_night[group][1] += len(wins)
    total_night = sum(v[0] for v in group_night.values()) / max(1, sum(v[1] for v in group_night.values()))
    best, best_score = None, None
    for sd in range(args.seed, args.seed + 300):
        cand = split_groups(group_place, (0.7, 0.15, 0.15), sd)
        score = 0.0
        for split in ("train", "val", "test"):
            nn = sum(group_night[g][0] for g, s in cand.items() if s == split)
            tt = sum(group_night[g][1] for g, s in cand.items() if s == split)
            score += abs((nn / tt if tt else 0) - total_night)
        if best_score is None or score < best_score:
            best, best_score = cand, score
    assign = best
    fine_classes = list(FINE_NAMES.keys())
    os.makedirs(args.out, exist_ok=True)
    summary = {}
    for split in ("train", "val", "test"):
        X, y, yf, cl, gr, dns, pls, starts = [], [], [], [], [], [], [], []
        for name, group, place, dn, wins in clips:
            if assign[group] != split:
                continue
            for s, x, c, f in wins:
                X.append(x); y.append(c); yf.append(fine_classes.index(f))
                cl.append(name); gr.append(group); dns.append(dn); pls.append(place); starts.append(s * args.fps_step)
        if not X:
            print(f"[{split}] 구간 없음")
            continue
        np.savez_compressed(os.path.join(args.out, f"{split}.npz"), X=np.stack(X), y=np.array(y), y_fine=np.array(yf),
                            clip=np.array(cl), group=np.array(gr), day_night=np.array(dns), place=np.array(pls),
                            start=np.array(starts))
        cnt = Counter(y)
        summary[split] = {
            "구간 수": len(y), "클립 수": len(set(cl)), "건물 수": len(set(gr)),
            "정상/전조/침입시도": [cnt[0], cnt[1], cnt[2]],
            "야간 구간 비율": round(sum(1 for d in dns if d == "night") / len(dns), 3),
        }
        print(f"[{split}] {summary[split]}")
    meta = {"config": vars(args), "joints": JOINTS, "coarse_classes": COARSE_NAMES,
            "fine_classes": fine_classes, "fine_names": FINE_NAMES, "summary": summary,
            "group_split": assign, "skipped": dict(skipped)}
    with open(os.path.join(args.out, "meta.json"), "w", encoding="utf-8") as fp:
        json.dump(meta, fp, ensure_ascii=False, indent=2)
    print("건너뛴 클립:", dict(skipped))
    print("저장 완료:", os.path.abspath(args.out))


if __name__ == "__main__":
    main()
