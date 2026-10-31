"""월담 데이터 포즈 추출 (AI-13): 영상 + 구간 라벨 CSV → 스켈레톤 학습 데이터(npz)

문 앞 데이터(ai/baseline/prepare_door_dataset.py)와 같은 형식으로 만든다.
보간·구간 나누기·정규화·관절 순서는 prepare_door_dataset.py를 import해서 그대로 쓴다(복사하지 않음).

사용법 (레포 루트에서, 한 줄로 npz + 스켈레톤 그림까지):
  python ai/tools/extract_pose.py --videos <영상 폴더> --labels ai/labeling/labels_place08.csv <다른 라벨 CSV ...> \
      --segments segments_outsidedoor_05.csv --exclude-clips ai/labeling/exclude_clips.csv --out ai/data/climb --device cuda

  # CPU로 1클립만 먼저 시험 (가벼운 모델)
  python ai/tools/extract_pose.py --videos <영상 폴더> --labels ai/labeling/labels_place08.csv --out runs/pose_test \
      --device cpu --limit-clips 1 --det-model yolo11n.pt --pose-model yolo11n-pose.pt

  # 라벨 없이 포즈만 뽑기 (문 앞 클립 등, AI-14 정답 관절 비교용) → <out>/cache/<영상>.npz
  python ai/tools/extract_pose.py --videos <영상 폴더> --out runs/pose_door --raw-only --device cuda

처리:
  1) 라벨 구간 앞뒤 --margin 초만 읽음 (4K 전체를 돌리지 않음). 30fps → 15fps (--fps-step 2)
  2) 사람 검출(원본 프레임) → 사람 박스를 원본 해상도에서 잘라 포즈 추정 → COCO17 관절을 원본 좌표로 복원
     - 같은 사람 추적: 이전 박스와 IoU 최대(>0.3), 없으면 이전 위치에서 가장 가까운 박스(--track-gate 안).
       놓쳐도 --track-memory 프레임까지 마지막 박스를 기억 (다른 사람·물체로 바뀌는 것 방지)
  3) COCO17 → 15점 (prepare_door_dataset.JOINTS 순서, Neck·MidHip은 양쪽 평균) + 도어락 16번째 점은 결측
  4) prepare_door_dataset.interpolate / make_windows로 보간·48프레임 구간·정규화
     - 구간의 80% 이상이 step_over·climb_wall → 월담(1), pulling·walking → 음성(0)
     - 라벨 없는 프레임이 20%를 넘거나 섞인 구간은 제외하고 개수를 meta.json에 기록
     - --contain-positive(기본 off): 위에서 빠졌어도 라벨 도구 양성 구간이 통째로 들어가고 pulling·walking이 없으면
       월담으로 추가 (짧은 월담용, #52). 추가한 개수는 meta.json contain_positive에 기록
     - --xml-pulling(기본 off): segments CSV의 xml pulling도 음성으로 추가 (unlabeled-videos 권장)
  5) 장소 단위로 train/val/test 분할 → npz (문 앞 데이터와 같은 키) + meta.json + 스켈레톤 그림

출력 (--out):
  train.npz / val.npz / test.npz
    X      : (N, 48, 16, 3) float16  [x, y, 신뢰도(1=관측, 0.5=보간, 0=결측)], 16번째 점(도어락)은 항상 0
    y      : (N,) 음성0 / 월담1
    y_fine : (N,) FINE_CLASSES 인덱스 (step_over, climb_wall, pulling, walking)
    clip, group, day_night, place, start : 문 앞 데이터와 같은 메타데이터 (start는 원본 프레임 번호)
  meta.json, cache/<영상>.npz (프레임별 관절, 다시 돌릴 때 재사용), viz/*.png (무작위 구간 스켈레톤)
"""
import argparse
import csv
import glob
import json
import os
import random
import re
import sys
from collections import Counter, defaultdict

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "baseline"))
from prepare_door_dataset import JOINTS, interpolate, make_windows  # noqa: E402  (문 앞 데이터와 같은 처리)

POSITIVE = ("step_over", "climb_wall")
NEGATIVE = ("pulling", "walking")
FINE_CLASSES = list(POSITIVE + NEGATIVE)
CLASS_NAMES = ["음성", "월담"]
CLASS_EN = ["neg", "climb"]  # 그림 제목용 (기본 글꼴에 한글이 없음)
VIDEO_EXT = (".mp4", ".avi", ".mov", ".mkv")
TRACKER_VERSION = "v2-near"  # _pick을 바꾸면 올려서 예전 캐시를 무효화

# COCO17: 0 nose 1 leye 2 reye 3 lear 4 rear 5 lsho 6 rsho 7 lelb 8 relb 9 lwri 10 rwri
#         11 lhip 12 rhip 13 lknee 14 rknee 15 lank 16 rank
# JOINTS(15점): Nose Neck RSho RElb RWri LSho LElb LWri MidHip RHip RKnee RAnk LHip LKnee LAnk (+ DoorLock)
COCO_TO_15 = [0, (5, 6), 6, 8, 10, 5, 7, 9, (11, 12), 12, 14, 16, 11, 13, 15]
assert len(COCO_TO_15) == 15 and JOINTS[15] == "DoorLock"
EDGES = [(0, 1), (1, 2), (2, 3), (3, 4), (1, 5), (5, 6), (6, 7), (1, 8), (8, 9), (9, 10), (10, 11),
         (8, 12), (12, 13), (13, 14)]


# ───────────────────────── 입력 ─────────────────────────

def find_videos(roots):
    out = {}
    for root in roots:
        paths = [root] if os.path.isfile(root) else glob.glob(os.path.join(root, "**", "*"), recursive=True)
        for p in paths:
            if p.lower().endswith(VIDEO_EXT):
                name = os.path.basename(p)
                if name in out and os.path.abspath(out[name]) != os.path.abspath(p):
                    sys.exit(f"같은 파일명이 여러 폴더에 있습니다: {name}")
                out[name] = p
    return out


def read_exclude(paths):
    """제외 목록 CSV(열: video, reason) → {영상 파일명: 사유}. 확장자 없이 적어도 됨."""
    out = {}
    for path in paths:
        with open(path, newline="", encoding="utf-8-sig") as f:
            for r in csv.DictReader(f):
                v = os.path.basename((r.get("video") or "").strip())
                if v and not v.startswith("#"):
                    out[v] = (r.get("reason") or "").strip()
    return out


def is_excluded(name, excl):
    return name in excl or os.path.splitext(name)[0] in excl


def read_segments(label_csvs, segment_csvs, xml_walking, xml_pulling="none"):
    """영상 → [(start, end, action, 출처)]. 라벨 도구 CSV가 우선이고, xml walking·pulling은 옵션에 따라 추가.
    반환: segs, xml에서 추가한 구간 수 {action: n}"""
    segs = defaultdict(list)
    for path in label_csvs:
        with open(path, newline="", encoding="utf-8-sig") as f:
            for r in csv.DictReader(f):
                if not (r.get("video") or "").strip():
                    continue
                act = (r.get("action") or "").strip()
                if act in FINE_CLASSES:
                    segs[r["video"].strip()].append((int(r["start_frame"]), int(r["end_frame"]), act, "label"))
    own = {v for v, ss in segs.items() if ss}
    n_xml = Counter()
    mode = {"walking": xml_walking, "pulling": xml_pulling}
    for path in segment_csvs:  # count_labels.py xml 출력: xml, video, action, start_frame, end_frame, time, location
        with open(path, newline="", encoding="utf-8-sig") as f:
            for r in csv.DictReader(f):
                act = (r.get("action") or "").strip()
                if act not in mode or mode[act] == "none":
                    continue
                v = os.path.basename((r.get("video") or "").strip())
                if mode[act] == "unlabeled-videos" and v in own:
                    continue  # 우리가 다시 표시한 영상은 xml 구간을 쓰지 않음 (넘는 장면이 음성이 되지 않게)
                segs[v].append((int(r["start_frame"]), int(r["end_frame"]), act, "xml"))
                n_xml[act] += 1
    return segs, n_xml


def clip_info(name):
    base = os.path.splitext(name)[0]
    m = re.search(r"place\d+", base, re.I)
    place = m.group(0).upper() if m else "?"
    scene = base.split("_")[0]  # 예: 153-1 (같은 장면의 cam01·cam02가 같은 값)
    dn = "night" if re.search(r"night", base, re.I) else ("day" if re.search(r"day", base, re.I) else "?")
    return place, scene, dn


# ───────────────────────── 포즈 추정 ─────────────────────────

class PoseExtractor:
    """사람 검출 → 원본 해상도에서 잘라 포즈 추정. ultralytics YOLO 사용."""

    def __init__(self, det_model, pose_model, device, det_imgsz, pose_imgsz, det_conf, pad,
                 track_memory=8, track_gate=1.0):
        from ultralytics import YOLO
        self.det, self.pose = YOLO(det_model), YOLO(pose_model)
        self.device, self.det_imgsz, self.pose_imgsz = device, det_imgsz, pose_imgsz
        self.det_conf, self.pad = det_conf, pad
        self.track_memory, self.track_gate = track_memory, track_gate
        self.reset()

    def reset(self):
        """영상이 바뀔 때 추적 상태 초기화"""
        self.prev = None  # 마지막으로 고른 사람 박스 (같은 사람을 따라가기 위해)
        self.miss = 0     # prev 이후 연속으로 놓친 프레임 수
        self.stats = Counter()  # first / iou / near / held / lost / reacquire

    @staticmethod
    def _iou(a, b):
        x1, y1, x2, y2 = max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])
        inter = max(0.0, x2 - x1) * max(0.0, y2 - y1)
        ua = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return inter / ua if ua > 0 else 0.0

    def _pick(self, boxes):
        """같은 사람을 따라가도록 박스 하나를 고른다. 못 고르면 None.

        - 처음(또는 track_memory 프레임 넘게 놓친 뒤): 가장 큰 박스
        - 그 밖: 마지막 박스(prev)와 IoU가 0.3을 넘는 박스 중 IoU 최대,
          없으면 중심이 prev 중심에서 가장 가까운 박스. 단, 거리가 gate 안일 때만
          (gate = track_gate × prev 대각선 × (1 + 놓친 프레임 수) → 놓친 동안 움직였을 만큼 넓힘)
        - gate 밖이거나 박스가 없으면 '놓침'. prev는 track_memory 프레임까지 기억했다가
          그 뒤에는 지우고 다음 검출에서 가장 큰 박스로 다시 잡는다.
        """
        boxes = np.asarray(boxes, dtype=np.float64).reshape(-1, 4)
        if self.prev is not None and self.miss > self.track_memory:
            self.prev, self.miss = None, 0
            self.stats["lost"] += 1
        if self.prev is None:
            if not len(boxes):
                return None
            areas = (boxes[:, 2] - boxes[:, 0]) * (boxes[:, 3] - boxes[:, 1])
            self.stats["first" if not self.stats else "reacquire"] += 1
            return self._take(boxes[int(np.argmax(areas))])
        if len(boxes):
            ious = np.array([self._iou(b, self.prev) for b in boxes])
            if ious.max() > 0.3:
                self.stats["iou"] += 1
                return self._take(boxes[int(np.argmax(ious))])
            pc = (self.prev[:2] + self.prev[2:]) / 2
            dist = np.linalg.norm((boxes[:, :2] + boxes[:, 2:]) / 2 - pc, axis=1)
            diag = np.linalg.norm(self.prev[2:] - self.prev[:2])
            j = int(np.argmin(dist))
            if dist[j] <= self.track_gate * diag * (1 + self.miss):
                self.stats["near"] += 1
                return self._take(boxes[j])
        self.miss += 1  # 놓침: prev는 그대로 기억
        self.stats["held"] += 1
        return None

    def _take(self, box):
        self.prev, self.miss = np.asarray(box, dtype=np.float64), 0
        return self.prev

    def __call__(self, frame):
        """frame(BGR, 원본 해상도) → (17, 3) COCO 관절 [x, y, conf] 원본 좌표, 사람이 없으면 None"""
        h, w = frame.shape[:2]
        r = self.det(frame, classes=[0], conf=self.det_conf, imgsz=self.det_imgsz, device=self.device, verbose=False)[0]
        boxes = r.boxes.xyxy.cpu().numpy() if r.boxes is not None else np.zeros((0, 4))
        box = self._pick(boxes)
        if box is None:
            return None
        bw, bh = box[2] - box[0], box[3] - box[1]
        x1, y1 = int(max(0, box[0] - bw * self.pad)), int(max(0, box[1] - bh * self.pad))
        x2, y2 = int(min(w, box[2] + bw * self.pad)), int(min(h, box[3] + bh * self.pad))
        crop = frame[y1:y2, x1:x2]
        if crop.size == 0:
            return None
        p = self.pose(crop, imgsz=self.pose_imgsz, device=self.device, verbose=False)[0]
        if p.keypoints is None or len(p.keypoints.data) == 0:
            return None
        kd = p.keypoints.data.cpu().numpy()  # (n, 17, 3)
        pb = p.boxes.xyxy.cpu().numpy()
        # 잘라낸 영역에 사람이 여럿이면, 검출 박스(잘라낸 영역 좌표)와 가장 많이 겹치는 사람
        db = np.array([box[0] - x1, box[1] - y1, box[2] - x1, box[3] - y1])
        k = kd[int(np.argmax([self._iou(b, db) for b in pb]))].copy()
        k[:, 0] += x1
        k[:, 1] += y1
        return k


def coco_to_15(k17, thr):
    """(17,3) → (16,2) NaN=결측. Neck·MidHip은 양쪽이 모두 보일 때만 평균. 16번째(도어락)는 항상 결측."""
    out = np.full((16, 2), np.nan, dtype=np.float32)
    if k17 is None:
        return out
    ok = k17[:, 2] >= thr
    for j, src in enumerate(COCO_TO_15):
        if isinstance(src, tuple):
            if ok[src[0]] and ok[src[1]]:
                out[j] = (k17[src[0], :2] + k17[src[1], :2]) / 2
        elif ok[src]:
            out[j] = k17[src, :2]
    return out


def extract_clip(path, f0, f1, step, extractor, thr, max_frames=None):
    """원본 프레임 f0~f1을 step 간격으로 읽어 포즈 추정. 반환: frames(원본 번호), kp(T,16,2), raw(T,17,3)"""
    import cv2
    cap = cv2.VideoCapture(path)
    n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    f0, f1 = max(0, f0), min(n - 1, f1) if n > 0 else f1
    cap.set(cv2.CAP_PROP_POS_FRAMES, f0)
    frames, kps, raws = [], [], []
    extractor.reset()
    f = f0
    while f <= f1:
        ok, img = cap.read()
        if not ok:
            break
        if (f - f0) % step == 0:
            k = extractor(img)
            frames.append(f)
            kps.append(coco_to_15(k, thr))
            raws.append(k if k is not None else np.full((17, 3), np.nan, np.float32))
            if max_frames and len(frames) >= max_frames:
                break
        f += 1
    cap.release()
    return np.array(frames, np.int64), np.array(kps, np.float32).reshape(-1, 16, 2), np.array(raws, np.float32).reshape(-1, 17, 3)


# ───────────────────────── 구간·분할·그림 ─────────────────────────

def frame_labels(frames, segs):
    """줄인 프레임마다 coarse(-1 없음 / 0 음성 / 1 월담)와 fine(action 이름). 라벨 도구 구간이 xml보다 우선."""
    coarse = np.full(len(frames), -1, np.int64)
    fine = np.array([""] * len(frames), dtype=object)
    for pri in ("xml", "label"):  # 나중에 칠한 것이 우선 → label이 xml을 덮어씀
        for s, e, act, src in segs:
            if src != pri:
                continue
            m = (frames >= s) & (frames <= e)
            coarse[m] = 1 if act in POSITIVE else 0
            fine[m] = act
    return coarse, fine


def count_excluded(coarse, win, stride, kept_starts):
    """라벨이 있는 프레임을 하나라도 포함하지만 make_windows에서 빠진 구간 수"""
    kept = set(kept_starts)
    return sum(1 for s in range(0, len(coarse) - win + 1, stride)
               if (coarse[s:s + win] >= 0).any() and s not in kept)


def contained_windows(kp_i, conf, coarse, fine, frames, segs, win, stride, kept_starts):
    """--contain-positive: 짧은 월담 구간을 살리는 추가 판정 (#52 1안).

    purity를 못 넘은 구간이라도 아래 두 조건을 모두 만족하면 월담 구간으로 넣는다.
      1) 라벨 도구 양성 구간(step_over·climb_wall) 하나가 구간 안에 통째로 들어감
      2) 구간 안에 pulling·walking 라벨이 없음
    정규화는 make_windows를 그 구간 하나에만 다시 불러서 문 앞 데이터와 똑같이 처리한다
    (purity=0이면 남은 라벨이 양성뿐이라 다수결이 월담이 됨). make_windows 자체는 바꾸지 않는다.
    """
    pos = [(s, e) for s, e, act, src in segs if src == "label" and act in POSITIVE]
    if not pos:
        return []
    kept = set(kept_starts)
    out = []
    for w0 in range(0, len(coarse) - win + 1, stride):
        if w0 in kept:
            continue
        lo, hi = frames[w0], frames[w0 + win - 1]
        if not any(lo <= s and e <= hi for s, e in pos):
            continue
        if any(f in NEGATIVE for f in fine[w0:w0 + win]):
            continue
        res = make_windows(kp_i[w0:w0 + win], conf[w0:w0 + win], coarse[w0:w0 + win], fine[w0:w0 + win],
                           win, win, 0.0)
        out += [(w0 + s, x, c, f) for s, x, c, f in res if c == 1]
    return out


def assign_splits(places, split_map, seed):
    if split_map:
        m = dict(kv.split("=") for kv in split_map.split(","))
        missing = [p for p in places if p not in m]
        if missing:
            sys.exit(f"--split-map에 없는 장소: {missing}")
        return m
    # 기본: 장소 단위. 구간이 가장 많은 장소 → train, 나머지는 val/test에 번갈아 배정
    order = sorted(places, key=lambda p: -places[p])
    rng = random.Random(seed)
    rest = order[1:]
    rng.shuffle(rest)
    m = {order[0]: "train"}
    for i, p in enumerate(rest):
        m[p] = "val" if i % 2 == 0 else "test"
    return m


def draw_window(x, title, path):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    idx = np.linspace(0, len(x) - 1, 6).astype(int)
    fig, axes = plt.subplots(1, 6, figsize=(15, 3.4))
    for ax, t in zip(axes, idx):
        p, c = x[t, :15, :2].astype(np.float32), x[t, :15, 2].astype(np.float32)
        for a, b in EDGES:
            if c[a] > 0 and c[b] > 0:
                ax.plot([p[a, 0], p[b, 0]], [p[a, 1], p[b, 1]], "-", color="#3b6ea5", lw=2)
        vis = c > 0
        ax.scatter(p[vis, 0], p[vis, 1], s=12, c=np.where(c[vis] < 1, "#e0a030", "#1d3557"), zorder=3)
        ax.set_xlim(-2.5, 2.5)
        ax.set_ylim(3, -3)  # 영상 좌표: y가 아래로 커짐
        ax.set_aspect("equal")
        ax.set_title(f"t={t}", fontsize=9)
        ax.axis("off")
    fig.suptitle(title, fontsize=10)
    fig.tight_layout()
    fig.savefig(path, dpi=80)
    plt.close(fig)


# ───────────────────────── 메인 ─────────────────────────

def main():
    ap = argparse.ArgumentParser(description="월담 데이터 포즈 추출 (AI-13)")
    ap.add_argument("--videos", nargs="+", required=True, help="영상 파일 또는 폴더 (하위 폴더 포함)")
    ap.add_argument("--labels", nargs="*", default=[], help="라벨 도구 CSV (video, action, start_frame, end_frame)")
    ap.add_argument("--segments", nargs="*", default=[], help="count_labels.py xml 출력 CSV (xml walking 음성용)")
    ap.add_argument("--exclude-clips", nargs="*", default=[],
                    help="제외 목록 CSV (열: video, reason). 추적 오류 등으로 쓰지 않을 영상. 예: ai/labeling/exclude_clips.csv")
    ap.add_argument("--xml-walking", choices=["unlabeled-videos", "all", "none"], default="unlabeled-videos",
                    help="xml walking 구간을 음성으로 쓸 범위 (기본: 우리가 다시 표시하지 않은 영상만)")
    ap.add_argument("--xml-pulling", choices=["none", "unlabeled-videos", "all"], default="none",
                    help="xml pulling 구간을 음성(어려운 정상)으로 쓸 범위 (기본 off, 쓰면 unlabeled-videos 권장)")
    ap.add_argument("--out", default="ai/data/climb")
    ap.add_argument("--device", default="cpu", help="cpu / cuda / 0")
    ap.add_argument("--det-model", default="yolo11m.pt")
    ap.add_argument("--pose-model", default="yolo11m-pose.pt")
    ap.add_argument("--det-imgsz", type=int, default=1280, help="검출 입력 크기 (4K CCTV는 사람이 작아서 크게)")
    ap.add_argument("--pose-imgsz", type=int, default=384, help="잘라낸 사람 영역의 포즈 입력 크기")
    ap.add_argument("--det-conf", type=float, default=0.3)
    ap.add_argument("--kp-thr", type=float, default=0.3, help="이보다 낮은 관절 신뢰도는 결측")
    ap.add_argument("--pad", type=float, default=0.15, help="사람 박스를 잘라낼 때 여백 비율")
    ap.add_argument("--track-memory", type=int, default=8,
                    help="사람을 놓쳐도 마지막 박스를 기억할 프레임 수 (추정한 프레임 기준, 15fps에서 8 ≈ 0.5초)")
    ap.add_argument("--track-gate", type=float, default=1.0,
                    help="이전 박스 중심에서 이 배수 × 박스 대각선 안의 가장 가까운 박스만 같은 사람으로 봄")
    ap.add_argument("--margin", type=float, default=3.0, help="라벨 구간 앞뒤로 읽을 초")
    ap.add_argument("--fps-step", type=int, default=2, help="2 → 30fps를 15fps로 (문 앞 데이터와 같게)")
    ap.add_argument("--win", type=int, default=48)
    ap.add_argument("--stride", type=int, default=8, help="구간 간격 (월담 데이터가 적어서 문 앞(16)보다 촘촘히)")
    ap.add_argument("--purity", type=float, default=0.8, help="구간 내 같은 라벨 비율 최소값 (명세 80%%)")
    ap.add_argument("--contain-positive", action="store_true",
                    help="purity를 못 넘어도 라벨 도구 양성 구간이 통째로 들어가고 pulling·walking이 없는 구간을 월담으로 추가 (기본 off, #52)")
    ap.add_argument("--max-gap", type=int, default=8, help="보간할 최대 결측 길이 (문 앞 데이터와 같게)")
    ap.add_argument("--split-map", default="", help='장소별 분할 지정, 예: "PLACE08=train,PLACE03=val,PLACE01=test"')
    ap.add_argument("--viz", type=int, default=20, help="스켈레톤 그림을 그릴 무작위 구간 수")
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--limit-clips", type=int, default=0, help="시험용: 앞에서부터 N개 영상만")
    ap.add_argument("--max-frames", type=int, default=0, help="시험용: 영상마다 최대 N프레임만 추정")
    ap.add_argument("--raw-only", action="store_true", help="라벨 없이 프레임별 관절만 cache/에 저장 (문 앞 클립 등)")
    args = ap.parse_args()

    videos = find_videos(args.videos)
    if not videos:
        sys.exit(f"영상이 없습니다: {args.videos}")
    segs, n_xml = read_segments(args.labels, args.segments, args.xml_walking, args.xml_pulling)
    if args.raw_only:
        targets = sorted(videos)
    else:
        targets = sorted(v for v in segs if v in videos)
        no_video = sorted(set(segs) - set(videos))
        if no_video:
            print(f"※ 라벨은 있지만 영상이 없는 {len(no_video)}개는 건너뜀: {no_video[:3]}{' ...' if len(no_video) > 3 else ''}")
    excl = read_exclude(args.exclude_clips)
    excluded_clips = {v: (excl.get(v) or excl.get(os.path.splitext(v)[0], "")) for v in targets if is_excluded(v, excl)}
    if excluded_clips:
        targets = [v for v in targets if v not in excluded_clips]
        print(f"※ 제외 목록으로 {len(excluded_clips)}개 영상 제외: {sorted(excluded_clips)}")
    unmatched = sorted(v for v in excl if not any(v in (t, os.path.splitext(t)[0]) for t in excluded_clips))
    if unmatched:
        print(f"※ 제외 목록에 있지만 이번 입력에 없는 영상 {len(unmatched)}개 (오타 확인): {unmatched[:3]}")
    if args.limit_clips:
        targets = targets[:args.limit_clips]
    if not targets:
        sys.exit("처리할 영상이 없습니다. --labels와 --videos의 파일명이 맞는지 확인하세요.")
    print(f"영상 {len(targets)}개, 라벨 구간 {sum(len(segs[v]) for v in targets)}개 (xml walking {n_xml['walking']}개·pulling {n_xml['pulling']}개 포함), 장치 {args.device}")

    os.makedirs(os.path.join(args.out, "cache"), exist_ok=True)
    # 추적 방식이나 모델이 바뀌면 예전 캐시를 쓰지 않도록 캐시에 같이 기록 (값이 다르면 다시 추정)
    tracker_tag = (f"{TRACKER_VERSION}|{args.det_model}|{args.pose_model}|{args.det_imgsz}|{args.pose_imgsz}|"
                   f"{args.det_conf}|{args.pad}|{args.track_memory}|{args.track_gate}")
    extractor = None
    clips, excluded, no_person, added = [], Counter(), Counter(), Counter()
    tracking = {}
    for k, name in enumerate(targets, 1):
        import cv2
        cap = cv2.VideoCapture(videos[name])
        fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
        n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
        cap.release()
        ss = segs.get(name, [])
        mg = int(round(args.margin * fps))
        f0, f1 = (min(s for s, _, _, _ in ss) - mg, max(e for _, e, _, _ in ss) + mg) if ss else (0, n - 1)
        cache = os.path.join(args.out, "cache", os.path.splitext(name)[0] + ".npz")
        hit = False
        if os.path.exists(cache):
            c = np.load(cache)
            hit = (str(c["tracker"]) if "tracker" in c.files else "") == tracker_tag and (int(c["f0"]) <= max(0, f0) and int(c["step"]) == args.fps_step
                   and int(c["f1"]) >= min(n - 1, f1) - (args.fps_step - 1))  # step 간격 때문에 끝이 최대 step-1 모자랄 수 있음
        if hit:
            frames, kp = c["frames"], c["kp"]
            sel = (frames >= f0) & (frames <= f1)
            frames, kp = frames[sel], kp[sel]
            print(f"[{k}/{len(targets)}] {name}  캐시 사용 ({len(frames)}프레임)")
        else:
            if extractor is None:
                extractor = PoseExtractor(args.det_model, args.pose_model, args.device, args.det_imgsz,
                                          args.pose_imgsz, args.det_conf, args.pad, args.track_memory, args.track_gate)
            frames, kp, raw = extract_clip(videos[name], f0, f1, args.fps_step, extractor, args.kp_thr,
                                           args.max_frames or None)
            # 실제로 읽은 마지막 프레임까지만 캐시 범위로 기록 (--max-frames나 읽기 실패로 일찍 멈춘 경우 재사용 안 되게)
            last = int(frames[-1]) if len(frames) else max(0, f0) - 1
            np.savez_compressed(cache, frames=frames, kp=kp, raw_coco17=raw, f0=max(0, f0), f1=last,
                                step=args.fps_step, fps=fps, tracker=tracker_tag)
            miss = int(np.isnan(kp[:, :15, 0]).all(axis=1).sum()) if len(kp) else 0  # 15개 관절이 모두 결측
            tracking[name] = dict(extractor.stats)
            print(f"[{k}/{len(targets)}] {name}  {len(frames)}프레임 추정, 사람 못 찾은 프레임 {miss} "
                  f"({miss / max(len(frames), 1):.0%}), 추적 {dict(extractor.stats)}")
        no_person[name] = int(np.isnan(kp[:, :15, 0]).all(axis=1).sum()) if len(kp) else 0
        if args.raw_only:
            continue
        coarse, fine = frame_labels(frames, ss)
        kp_i, conf = interpolate(kp, args.max_gap)
        wins = make_windows(kp_i, conf, coarse, fine, args.win, args.stride, args.purity)
        if args.contain_positive:
            extra = contained_windows(kp_i, conf, coarse, fine, frames, ss, args.win, args.stride, [w[0] for w in wins])
            added[name] = len(extra)
            wins = sorted(wins + extra, key=lambda w: w[0])
        excluded[name] = count_excluded(coarse, args.win, args.stride, [w[0] for w in wins])
        place, scene, dn = clip_info(name)
        # start: 원본 프레임 번호 (문 앞 데이터와 같은 의미)
        clips.append((name, f"{place}_{scene}", place, dn, [(int(frames[s]), x, c, f) for s, x, c, f in wins]))

    if args.raw_only:
        print(f"저장 완료 (관절만): {os.path.abspath(os.path.join(args.out, 'cache'))}")
        return

    place_n = Counter()
    for _, _, place, _, wins in clips:
        place_n[place] += len(wins)
    assign = assign_splits(place_n, args.split_map, args.seed)
    summary = {}
    all_wins = []
    for split in ("train", "val", "test"):
        X, y, yf, cl, gr, dns, pls, starts = [], [], [], [], [], [], [], []
        for name, group, place, dn, wins in clips:
            if assign.get(place) != split:
                continue
            for s, x, c, f in wins:
                X.append(x); y.append(c); yf.append(FINE_CLASSES.index(f))
                cl.append(name); gr.append(group); dns.append(dn); pls.append(place); starts.append(s)
                all_wins.append((split, name, s, x, c, f))
        if not X:
            print(f"[{split}] 구간 없음")
            continue
        np.savez_compressed(os.path.join(args.out, f"{split}.npz"), X=np.stack(X), y=np.array(y), y_fine=np.array(yf),
                            clip=np.array(cl), group=np.array(gr), day_night=np.array(dns), place=np.array(pls),
                            start=np.array(starts))
        cnt, fcnt = Counter(y), Counter(FINE_CLASSES[i] for i in yf)
        summary[split] = {"구간 수": len(y), "클립 수": len(set(cl)), "장소": sorted(set(pls)),
                          "음성/월담": [cnt[0], cnt[1]], "세부": dict(fcnt)}
        print(f"[{split}] {summary[split]}")

    viz_dir = os.path.join(args.out, "viz")
    os.makedirs(viz_dir, exist_ok=True)
    for old in glob.glob(os.path.join(viz_dir, "*.png")):  # 이전 실행 그림이 섞이지 않게
        os.remove(old)
    rng = random.Random(args.seed)
    picks = rng.sample(all_wins, min(args.viz, len(all_wins)))
    for i, (split, name, s, x, c, f) in enumerate(picks, 1):
        title = f"[{split}] {name}  start={s}  {CLASS_EN[c]} ({f})"
        draw_window(x, title, os.path.join(viz_dir, f"{i:02d}_{os.path.splitext(name)[0]}_{s}.png"))

    meta = {"config": vars(args), "joints": JOINTS, "coco_to_15": [list(s) if isinstance(s, tuple) else s for s in COCO_TO_15],
            "classes": CLASS_NAMES, "fine_classes": FINE_CLASSES, "split": assign, "summary": summary,
            "excluded_windows": {"total": sum(excluded.values()), "by_clip": dict(excluded),
                                 "rule": "라벨 없는 프레임 20% 초과 또는 라벨이 섞인 구간"},
            "contain_positive": {"enabled": args.contain_positive, "added_total": sum(added.values()),
                                 "by_clip": dict(added),
                                 "rule": "purity 통과 또는 (라벨 도구 양성 구간이 구간 안에 통째로 포함 + pulling·walking 없음)"},
            "frames_without_person": dict(no_person),
            "excluded_clips": excluded_clips,
            "xml_segments": dict(n_xml),
            "tracking": {"version": TRACKER_VERSION, "by_clip": tracking,
                         "note": "이번 실행에서 새로 추정한 클립만 (캐시 사용 클립은 없음). held=놓친 프레임, lost=기억 초과로 초기화"},
            "viz": len(picks)}
    with open(os.path.join(args.out, "meta.json"), "w", encoding="utf-8") as fp:
        json.dump(meta, fp, ensure_ascii=False, indent=2)
    if args.contain_positive:
        print(f"--contain-positive로 추가한 월담 구간 {sum(added.values())}개 (meta.json contain_positive)")
    print(f"제외한 구간 {sum(excluded.values())}개 (meta.json에 영상별 기록), 스켈레톤 그림 {len(picks)}장 → {viz_dir}")
    print("저장 완료:", os.path.abspath(args.out))


if __name__ == "__main__":
    main()
