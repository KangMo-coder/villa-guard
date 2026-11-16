"""AI-17 준비: AIHub 문 앞(C021) 영상에서 YOLO로 관절을 다시 뽑아 data_door와 같은 형식의 npz를 만든다

지금 data_door는 AIHub 정답 관절(라벨 JSON의 keypoints)로 만들었고, 추론(AI-6)은 YOLO 관절을 쓴다.
관절 출처가 달라서 생기는 차이를 없애려고, 같은 클립을 YOLO로 다시 뽑아 같은 분할·같은 키로 저장한다.
라벨(정상/전조/침입 시도, 세부 코드)과 도어락 점은 라벨 JSON에서 그대로 가져오고, 사람 관절 15점만 YOLO로 바꾼다.

세 단계로 나눠 돌린다 (각 단계는 따로 실행 가능):

  1) list    : 라벨 zip → 필요한 영상 목록 CSV (원천 zip을 골라 받을 때 사용)
     python ai/tools/reextract_door_yolo.py list --labels <라벨 zip 폴더> --ref data_door --out runs/door_yolo

  2) extract : 영상 폴더 또는 원천 zip 단위로 관절 추출 → <out>/cache/<클립>.npz (클립마다 하나)
     python ai/tools/reextract_door_yolo.py extract --labels <라벨 zip 폴더> --videos <VS11.zip 등 zip 또는 폴더 ...> \
         --out runs/door_yolo --device cuda
     - zip은 풀지 않아도 된다. 영상 하나씩 --tmp 폴더에 꺼내 처리하고 바로 지운다 (디스크를 거의 안 씀)
     - 이미 처리한 클립(cache에 같은 설정으로 저장된 것)은 건너뛰므로, 멈췄다가 같은 명령으로 이어서 하면 된다
     - 설정(모델·입력 크기 등)을 바꾸면 예전 캐시는 쓰지 않고 다시 추출한다. --force는 무조건 다시
     - 실패한 클립은 <out>/failed.csv에 남고, 다음 실행 때 다시 시도한다
     - --viz N: 처음 N개 클립에서 정답 관절(초록)과 YOLO 관절(빨강)을 겹쳐 그린 그림 → <out>/viz/
     - TS를 나눠 받는 경우: zip 하나(또는 몇 개)를 받아 extract → failed.csv가 비었는지 확인 → 원본 zip 삭제 → 다음 zip.
       build는 라벨 zip과 cache만 있으면 되므로 원본을 지워도 된다 (--out은 매번 같은 폴더로)

  3) build   : 캐시 + 라벨 JSON → train/val/test.npz + meta.json (data_door와 같은 키)
     python ai/tools/reextract_door_yolo.py build --labels <라벨 zip 폴더> --ref data_door --out runs/door_yolo
     - 분할은 --ref(data_door)의 meta.json group_split을 그대로 쓴다 (건물 단위, 같은 seed로 정해진 결과)
     - 캐시가 없는 클립은 빼고 만든다 (VS만 받은 상태로도 시험 가능). 뺀 클립은 meta.json에 기록
     - 분할별 구간 수를 data_door와 나란히 출력해 비교한다

사람 짝짓기 (정답 사람 ↔ YOLO 사람):
  - 라벨에 사람 관절이 있는 프레임: 정답 관절을 감싸는 박스(가로·세로 --gt-pad만큼 넓힘)와 IoU가 가장 큰 YOLO 검출 박스.
    IoU가 --match-iou보다 작으면 그 프레임은 사람 결측 (다른 사람을 잘못 고르지 않게)
  - 라벨에 사람이 없는 프레임: --when-no-gt missing(기본)이면 결측. 관절 출처만 바꾸고 사람 유무는 data_door와 같게 두려는 것.
    track이면 추론처럼 직전 사람을 따라간다
  - 고른 박스를 잘라 포즈 추정하는 부분은 extract_pose.PoseExtractor를 그대로 쓴다 (추론 AI-6과 같은 설정)

  - 추론(AI-6)과 다른 점: 정답 사람과 짝지으므로, 추론에서 생기는 '엉뚱한 사람을 고르는 오류'(먼 사람·잘린 사람 추적 등)는
    이 학습 데이터에 들어가지 않는다. 관절 추정 오차(떨림·결측)만 추론과 같아진다

검출 설정 (det_model, pose_model, det_imgsz, pose_imgsz, det_conf, kp_thr, pad, track_memory, track_gate):
  기본값은 inference/settings.yaml의 detector 값을 읽는다 (학습 데이터와 추론 설정이 어긋나지 않게).
  settings.yaml이 없으면 같은 값(DETECTOR_FALLBACK)을 쓴다. 명령줄 옵션을 주면 그 값이 우선.
  쓴 값은 캐시 tag와 build의 meta.json(extract_settings)에 남는다

캐시 (<out>/cache/<클립>.npz): frames(원본 프레임 번호), raw_coco17 (T,17,3), box (T,4), iou (T,), match (T,),
  n_video·fps(영상 프레임 수·fps), n_label(라벨 프레임 수)
  match: 0 결측(라벨에 사람 없음) / 1 정답과 짝지음 / 2 정답은 있으나 맞는 검출 없음 / 3 추적(--when-no-gt track)
처리하는 프레임: 라벨 구간 첫 프레임 − win×step ~ 마지막 프레임 + win×step 중 --fps-step의 배수 프레임
  (data_door가 30fps 라벨을 [::2]로 줄인 것과 같은 프레임)
  - 프레임은 처음부터 순서대로 읽는다 (mp4의 seek는 키프레임 단위라 몇 장 어긋날 수 있고, 어긋나면 라벨과 관절이 통째로 밀림).
    --seek를 주면 f0로 바로 이동하되, 실제 위치가 f0가 아니면 처음부터 다시 읽는다
  - 캐시 버전 v2. v1 캐시라도 f0 == 0(라벨 구간이 영상 처음부터라 seek를 안 씀)이면 프레임이 같으므로
    extract는 건너뛰고 build는 그대로 쓴다 (검출 설정은 같아야 함). build meta.json의 v1_f0_zero_clips에 남김
  - 영상 프레임 수·fps가 라벨과 다르면 <out>/warnings.csv에 남긴다 (차이가 크면 그 클립은 확인 후 쓰기)
"""
import argparse
import csv
import glob
import json
import os
import re
import shutil
import sys
import tempfile
import time
import zipfile
from collections import Counter, defaultdict

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "baseline"))
sys.path.insert(0, HERE)
from prepare_door_dataset import (COARSE_NAMES, FINE_NAMES, JOINTS, interpolate, load_clip,  # noqa: E402
                                  make_windows)
from extract_pose import EDGES, PoseExtractor, coco_to_15  # noqa: E402

VERSION = "v2"  # 짝짓기·프레임 선택을 바꾸면 올려서 예전 캐시를 무효화 (v2: seek 대신 처음부터 읽기)
VIDEO_EXT = (".mp4", ".avi", ".mov", ".mkv")
MATCH_NAMES = ["no_gt", "matched", "gt_unmatched", "tracked"]
SETTINGS_PATH = os.path.join(HERE, "..", "..", "inference", "settings.yaml")
# settings.yaml이 없을 때 쓰는 값 (11/12 기준 inference/settings.yaml detector와 같음)
DETECTOR_FALLBACK = {"det_model": "yolo11m.pt", "pose_model": "yolo11m-pose.pt", "det_imgsz": 1280, "pose_imgsz": 384,
                     "det_conf": 0.3, "kp_thr": 0.3, "pad": 0.15, "track_memory": 8, "track_gate": 1.0}
LEN_WARN_FRAMES = 2      # 영상과 라벨 프레임 수가 이보다 많이 다르면 경고
FPS_WARN = 0.5           # 영상 fps가 --label-fps와 이보다 많이 다르면 경고


def detector_defaults(path=SETTINGS_PATH):
    """→ (검출 설정 dict, 출처 설명). inference/settings.yaml의 detector 값, 없으면 DETECTOR_FALLBACK"""
    vals = dict(DETECTOR_FALLBACK)
    if not os.path.exists(path):
        return vals, "기본값 (inference/settings.yaml 없음)"
    try:
        import yaml
        with open(path, encoding="utf-8") as f:
            det = (yaml.safe_load(f) or {}).get("detector", {})
    except Exception as e:  # PyYAML 없음, 형식 오류 등
        return vals, f"기본값 (settings.yaml 읽기 실패: {type(e).__name__})"
    for k in vals:
        if k in det:
            vals[k] = type(vals[k])(det[k])
    return vals, os.path.relpath(path)


# ───────────────────────── 라벨 ─────────────────────────

def fix_name(name):
    """zip 안 한글 경로가 cp437로 읽힌 경우 cp949로 되돌림 (표시용)"""
    try:
        return name.encode("cp437").decode("cp949")
    except (UnicodeEncodeError, UnicodeDecodeError):
        return name


def iter_labels(root, code):
    """→ (라벨 zip 이름, zip 안 폴더, json 파일 이름, bytes). prepare_door_dataset.iter_json과 같은 파일을 읽는다"""
    paths = [root] if os.path.isfile(root) else sorted(glob.glob(os.path.join(root, "**", "*"), recursive=True))
    for p in paths:
        base = os.path.basename(p)
        if p.lower().endswith(".json") and base.startswith(code):
            with open(p, "rb") as fp:
                yield "", os.path.basename(os.path.dirname(p)), base, fp.read()
        elif p.lower().endswith(".zip"):
            with zipfile.ZipFile(p) as z:
                for name in z.namelist():
                    b = os.path.basename(name)
                    if b.lower().endswith(".json") and b.startswith(code):
                        yield base, fix_name(os.path.dirname(name)), b, z.read(name)


def video_key(fname):
    """영상·라벨 이름 비교용 키. 라벨 JSON 이름은 건물을 S##, JSON 안 metadata.filename은 B##로 쓴 경우가 있어서
    (231/859클립) 둘을 같은 키로 맞춘다. 예: C021_A20_SY15_P01_B01_01DBS.mp4 → C021_A20_SY15_P01_S01_01DBS"""
    parts = os.path.splitext(os.path.basename(fname))[0].split("_")
    if len(parts) > 4 and re.fullmatch(r"[SB]\d+", parts[4], re.I):
        parts[4] = "S" + parts[4][1:]
    return "_".join(parts).upper()


def cache_path(out, clip_json):
    """캐시 이름은 라벨 JSON 이름 기준 (npz의 clip 값과 같음)"""
    return os.path.join(out, "cache", os.path.splitext(clip_json)[0] + ".npz")


def clip_group(name, md):
    parts = name.replace(".json", "").split("_")
    place = md.get("place") or (parts[3] if len(parts) > 3 else "?")
    building = parts[4] if len(parts) > 4 else "?"
    return place, f"{place}_{building}"


def load_labels(root, code):
    """클립 이름(.json) → dict(md, kp, coarse, fine, label_zip, folder). 파싱 실패는 건너뜀"""
    out, skipped = {}, Counter()
    for zname, folder, name, raw in iter_labels(root, code):
        try:
            loaded = load_clip(raw)
        except (json.JSONDecodeError, UnicodeDecodeError, KeyError, ValueError):
            skipped["파싱 실패"] += 1
            continue
        if loaded is None:
            skipped["프레임/구간 없음"] += 1
            continue
        md, kp, coarse, fine = loaded
        out[name] = dict(md=md, kp=kp, coarse=coarse, fine=fine, label_zip=zname, folder=folder)
    return out, skipped


def frame_range(coarse, win, step):
    """라벨이 있는 프레임 앞뒤로 win×step 프레임 여유를 둔 범위 (step의 배수에서 시작)"""
    lab = np.where(coarse >= 0)[0]
    if not len(lab):
        return None
    f0 = max(0, int(lab[0]) - win * step)
    f0 -= f0 % step
    f1 = min(len(coarse) - 1, int(lab[-1]) + win * step)
    return f0, f1


def read_ref(ref):
    path = os.path.join(ref, "meta.json")
    if not os.path.exists(path):
        sys.exit(f"--ref에 meta.json이 없어요: {path}")
    with open(path, encoding="utf-8") as f:
        meta = json.load(f)
    counts = Counter()
    for split in ("train", "val", "test"):
        npz = sorted(glob.glob(os.path.join(ref, f"{split}*.npz")))
        if npz:
            counts.update(np.load(npz[0], allow_pickle=False)["clip"].tolist())
    return meta, counts


# ───────────────────────── 1) list ─────────────────────────

def cmd_list(args):
    labels, skipped = load_labels(args.labels, args.code)
    meta, ref_counts = read_ref(args.ref) if args.ref else ({}, Counter())
    split_of = meta.get("group_split", {})
    os.makedirs(args.out, exist_ok=True)
    rows = []
    for name, d in sorted(labels.items(), key=lambda kv: (kv[1]["label_zip"], kv[0])):
        md = d["md"]
        _, group = clip_group(name, md)
        lz = d["label_zip"]
        size = md.get("file_size", "").replace("MB", "").strip()
        rows.append({
            "clip": name,
            "video_name_in_label": md.get("filename", ""),
            "label_zip": lz,
            "source_zip_guess": lz.replace("TL", "TS", 1).replace("VL", "VS", 1) if lz[:2] in ("TL", "VL") else "",
            "folder": d["folder"],
            "group": group,
            "split": split_of.get(group, ""),
            "used_in_data_door": "yes" if ref_counts.get(name, 0) else ("no" if ref_counts else ""),
            "data_door_windows": ref_counts.get(name, 0) if ref_counts else "",
            "file_size_mb": size,
            "length": md.get("length", ""),
            "day_night": md.get("Day_night", ""),
        })
    path = os.path.join(args.out, "door_clip_list.csv")
    with open(path, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)

    # 압축 파일별 요약 (어느 zip을 받아야 하는지)
    by_zip = defaultdict(lambda: [0, 0, 0.0])
    for r in rows:
        z = by_zip[r["source_zip_guess"] or r["label_zip"]]
        z[0] += 1
        z[1] += r["used_in_data_door"] == "yes"
        try:
            z[2] += float(r["file_size_mb"])
        except ValueError:
            pass
    spath = os.path.join(args.out, "door_zip_summary.csv")
    with open(spath, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.writer(f)
        w.writerow(["source_zip_guess", "clips", "used_in_data_door", "video_size_gb"])
        for z, (n, u, mb) in sorted(by_zip.items()):
            w.writerow([z, n, u if ref_counts else "", round(mb / 1024, 1)])
            print(f"  {z}: 클립 {n}개, data_door에 쓰인 클립 {u if ref_counts else '?'}개, 영상 {mb / 1024:.1f}GB")
    tot = sum(v[2] for v in by_zip.values()) / 1024
    print(f"전체 {len(rows)}클립, 영상 {tot:.1f}GB (라벨 metadata.file_size 합)")
    if ref_counts:
        miss = sorted(set(ref_counts) - set(labels))
        if miss:
            print(f"주의: data_door에는 있는데 라벨 폴더에 없는 클립 {len(miss)}개 (예: {miss[:3]})")
    if skipped:
        print("읽지 못한 라벨:", dict(skipped))
    print("저장:", os.path.abspath(path), "/", os.path.abspath(spath))


# ───────────────────────── 2) extract ─────────────────────────

def gt_box(pts, pad):
    ok = ~np.isnan(pts[:, 0])
    if ok.sum() < 2:
        return None
    x0, y0 = pts[ok].min(axis=0)
    x1, y1 = pts[ok].max(axis=0)
    w, h = max(x1 - x0, 1.0), max(y1 - y0, 1.0)
    return np.array([x0 - w * pad, y0 - h * pad, x1 + w * pad, y1 + h * pad], dtype=np.float64)


class GTMatchedExtractor(PoseExtractor):
    """PoseExtractor에서 사람 고르는 부분(_pick)만 바꿈: 정답 사람과 박스가 가장 많이 겹치는 검출.
    잘라서 포즈 추정·좌표 복원은 PoseExtractor 그대로 (추론과 같은 처리)"""

    def __init__(self, *a, match_iou=0.3, when_no_gt="missing", **kw):
        super().__init__(*a, **kw)
        self.match_iou, self.when_no_gt = match_iou, when_no_gt

    def set_gt(self, box):
        self.gt = box
        self.last_match, self.last_iou = 0, np.nan

    def _pick(self, boxes):
        boxes = np.asarray(boxes, dtype=np.float64).reshape(-1, 4)
        if self.gt is None:
            if self.when_no_gt == "track":
                b = super()._pick(boxes)
                self.last_match = 3 if b is not None else 0
                return b
            return None
        if not len(boxes):
            self.last_match = 2
            return None
        ious = np.array([self._iou(b, self.gt) for b in boxes])
        j = int(np.argmax(ious))
        self.last_iou = float(ious[j])
        if ious[j] < self.match_iou:
            self.last_match = 2
            return None
        self.last_match = 1
        return self._take(boxes[j])  # 추적 상태(prev)도 갱신 → --when-no-gt track일 때 이어서 따라감


def list_videos(paths):
    """→ [(영상 파일 이름, 출처 경로, zip 안 이름 또는 None)]. 폴더는 하위 폴더 포함, zip은 풀지 않고 목록만"""
    out = []
    for root in paths:
        files = [root] if os.path.isfile(root) else sorted(glob.glob(os.path.join(root, "**", "*"), recursive=True))
        for p in files:
            if p.lower().endswith(VIDEO_EXT):
                out.append((os.path.basename(p), p, None))
            elif p.lower().endswith(".zip"):
                with zipfile.ZipFile(p) as z:
                    for n in z.namelist():
                        if n.lower().endswith(VIDEO_EXT):
                            out.append((os.path.basename(n), p, n))
    return out


TAG_FIELDS = ["version", "det_model", "pose_model", "det_imgsz", "pose_imgsz", "det_conf", "pad", "track_memory",
              "track_gate", "match_iou", "gt_pad", "when_no_gt", "fps_step", "win"]  # cache_tag 순서


def cache_tag(args):
    return (f"{VERSION}|{args.det_model}|{args.pose_model}|{args.det_imgsz}|{args.pose_imgsz}|{args.det_conf}|"
            f"{args.pad}|{args.track_memory}|{args.track_gate}|{args.match_iou}|{args.gt_pad}|{args.when_no_gt}|"
            f"{args.fps_step}|{args.win}")


LEGACY_F0_OK = "v1"  # v1 캐시라도 f0 == 0이면 seek를 안 썼으므로 v2와 같은 프레임 → 그대로 씀 (VS 96클립 재추출 생략)


def tag_usable(cached_tag, f0, tag=None):
    """캐시를 지금 버전으로 쓸 수 있는지 → (쓸 수 있음, v1을 f0 == 0이라 통과시킴).
    tag를 주면 검출 설정까지 같아야 하고(extract), 안 주면 버전만 본다(build)"""
    ver, _, rest = str(cached_tag).partition("|")
    cur_ver, _, cur_rest = (tag or f"{VERSION}|").partition("|")
    if tag is not None and rest != cur_rest:
        return False, False
    if ver == cur_ver:
        return True, False
    if ver == LEGACY_F0_OK and f0 == 0:
        return True, True
    return False, False


def cache_f0(c):
    """캐시의 f0 (없으면 -1 → v1 통과 대상 아님)"""
    return int(c["f0"]) if "f0" in c.files else -1


def cache_ok(path, tag):
    if not os.path.exists(path):
        return False
    try:
        with np.load(path) as c:
            return tag_usable(c["tag"], cache_f0(c), tag)[0]
    except Exception:  # 쓰다가 멈춘 파일 등
        return False


def open_at(path, f0, seek):
    """f0 프레임 바로 앞에 놓인 VideoCapture → (cap, 실제로 seek를 썼는지).
    기본은 처음부터 grab()으로 f0장을 넘김 (디코딩만 하고 포즈 추정은 안 하므로 30초 클립이면 금방).
    seek=True면 POS_FRAMES로 이동한 뒤 실제 위치를 확인하고, 다르면 처음부터 다시 연다"""
    import cv2
    cap = cv2.VideoCapture(path)
    if not cap.isOpened():
        raise IOError("영상을 열 수 없음")
    if f0 == 0:
        return cap, False
    if seek:
        cap.set(cv2.CAP_PROP_POS_FRAMES, f0)
        if int(round(cap.get(cv2.CAP_PROP_POS_FRAMES))) == f0:
            return cap, True
        cap.release()
        cap = cv2.VideoCapture(path)
    for i in range(f0):
        if not cap.grab():
            cap.release()
            raise IOError(f"{f0}프레임까지 읽지 못함 ({i}프레임에서 끝남)")
    return cap, False


def length_warnings(n_video, fps, n_label, label_fps):
    """영상과 라벨의 프레임 수·fps 차이 → 경고 문장 목록 (리뷰 #81: 해상도는 scale로 맞추지만 길이·fps는 못 맞춤)"""
    out = []
    if n_video > 0 and abs(n_video - n_label) > LEN_WARN_FRAMES:
        out.append(f"프레임 수 영상 {n_video} / 라벨 {n_label} (차이 {n_video - n_label:+d})")
    if fps > 0 and abs(fps - label_fps) > FPS_WARN:
        out.append(f"fps 영상 {fps:.2f} / 라벨 {label_fps:g}")
    return out


def extract_video(path, d, args, ex):
    """→ dict(캐시 배열) 또는 예외. 라벨 범위 안 fps_step 배수 프레임만 추정"""
    import cv2
    rng = frame_range(d["coarse"], args.win, args.fps_step)
    if rng is None:
        raise ValueError("라벨 구간 없음")
    f0, f1 = rng
    cap, _ = open_at(path, f0, args.seek)
    n_video = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    fps = float(cap.get(cv2.CAP_PROP_FPS) or 0)
    w, h = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)), int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    lw, lh = float(d["md"].get("width") or w), float(d["md"].get("height") or h)
    scale = np.array([w / lw, h / lh])  # 라벨 좌표계와 영상 해상도가 다를 때 (보통 1)
    ex.reset()
    frames, raws, boxes, ious, match = [], [], [], [], []
    viz = []
    f = f0
    gt_kp = d["kp"]
    while f <= f1:
        ok, img = cap.read()
        if not ok:
            break
        if f % args.fps_step == 0:
            g = gt_kp[f, :15] * scale if f < len(gt_kp) else np.full((15, 2), np.nan)
            ex.set_gt(gt_box(g, args.gt_pad))
            k = ex(img)
            if k is None and ex.last_match in (1, 3):
                ex.last_match = 2 if ex.gt is not None else 0  # 박스는 골랐지만 포즈 추정 실패
            frames.append(f)
            raws.append(k if k is not None else np.full((17, 3), np.nan, np.float32))
            boxes.append(ex.prev.copy() if (k is not None and ex.prev is not None) else np.full(4, np.nan))
            ious.append(ex.last_iou)
            match.append(ex.last_match)
            if args.viz_this and k is not None and ex.gt is not None and len(viz) < 3 and f >= f0 + (f1 - f0) * len(viz) / 3:
                viz.append((f, img.copy(), g, k))
        f += 1
    cap.release()
    if not frames:
        raise IOError("프레임을 하나도 못 읽음")
    return dict(frames=np.array(frames, np.int64), raw_coco17=np.array(raws, np.float32).reshape(-1, 17, 3),
                box=np.array(boxes, np.float32).reshape(-1, 4), iou=np.array(ious, np.float32),
                match=np.array(match, np.int8), f0=f0, f1=int(frames[-1]), n_video=n_video, fps=fps,
                n_label=len(d["coarse"]), scale=scale.astype(np.float32)), viz


def draw_overlay(viz, kp_thr, path):
    import cv2
    tiles = []
    for f, img, g, k in viz:
        y = coco_to_15(k, kp_thr)[:15]
        for pts, col in ((g, (60, 200, 60)), (y, (40, 40, 230))):
            for a, b in EDGES:
                if not (np.isnan(pts[a]).any() or np.isnan(pts[b]).any()):
                    cv2.line(img, tuple(int(v) for v in pts[a]), tuple(int(v) for v in pts[b]), col, 3)
        ok = ~np.isnan(g[:, 0])
        if ok.any():  # 사람 주변만 잘라서 크게
            c = np.nanmean(np.vstack([g[ok], y[~np.isnan(y[:, 0])]]), axis=0)
            hh = int(max(200, (np.nanmax(g[:, 1]) - np.nanmin(g[:, 1])) * 1.4))
            x0, y0 = int(max(0, c[0] - hh)), int(max(0, c[1] - hh))
            img = img[y0:y0 + 2 * hh, x0:x0 + 2 * hh]
        img = cv2.resize(img, (480, 480))
        cv2.putText(img, f"frame {f}  green=GT red=YOLO", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 255, 255), 2)
        tiles.append(img)
    if tiles:
        cv2.imwrite(path, np.hstack(tiles))


def cmd_extract(args):
    labels, _ = load_labels(args.labels, args.code)
    if not labels:
        sys.exit("라벨 JSON을 못 찾았어요. --labels에 TL*/VL* zip이 있는 폴더를 주세요")
    vids = list_videos(args.videos)
    want = {video_key(n): n for n in labels}  # JSON 이름과 metadata.filename(B##)이 같은 키가 되게
    targets = [(v, src, inner) for v, src, inner in vids if video_key(v) in want]
    other = len(vids) - len(targets)
    os.makedirs(os.path.join(args.out, "cache"), exist_ok=True)
    tag = cache_tag(args)
    dup = Counter(want[video_key(v)] for v, _, _ in targets)
    if any(n > 1 for n in dup.values()):
        sys.exit(f"같은 클립 영상이 여러 개 있어요: {[k for k, n in dup.items() if n > 1][:5]}")
    todo = [t for t in targets if args.force or not cache_ok(cache_path(args.out, want[video_key(t[0])]), tag)]
    n_done = len(targets) - len(todo)
    if args.limit_clips:
        todo = todo[:args.limit_clips]
    print(f"영상 {len(vids)}개 중 라벨 있는 클립 {len(targets)}개 (라벨 없는 영상 {other}개는 무시), "
          f"이미 처리 {n_done}개 건너뜀, 이번에 처리 {len(todo)}개")
    print(f"검출 설정 ({args.detector_source}): det_conf {args.det_conf}, det_imgsz {args.det_imgsz}, "
          f"pose_imgsz {args.pose_imgsz}, {args.det_model} / {args.pose_model}")
    if not todo:
        return
    ex = GTMatchedExtractor(args.det_model, args.pose_model, args.device, args.det_imgsz, args.pose_imgsz,
                            args.det_conf, args.pad, args.track_memory, args.track_gate,
                            match_iou=args.match_iou, when_no_gt=args.when_no_gt)
    tmp_root = args.tmp or tempfile.mkdtemp(prefix="door_yolo_")
    os.makedirs(tmp_root, exist_ok=True)
    os.makedirs(os.path.join(args.out, "viz"), exist_ok=True)
    fail_path = os.path.join(args.out, "failed.csv")
    failed = {}
    if os.path.exists(fail_path):
        with open(fail_path, newline="", encoding="utf-8-sig") as f:
            failed = {r["video"]: r for r in csv.DictReader(f)}
    warn_path = os.path.join(args.out, "warnings.csv")
    warned = {}
    if os.path.exists(warn_path):
        with open(warn_path, newline="", encoding="utf-8-sig") as f:
            warned = {r["video"]: r for r in csv.DictReader(f)}
    n_viz = len(glob.glob(os.path.join(args.out, "viz", "*.jpg")))
    t_start = time.time()
    open_zips = {}
    try:
        for i, (video, src, inner) in enumerate(todo, 1):
            name = want[video_key(video)]
            d = labels[name]
            cache = cache_path(args.out, name)
            t0 = time.time()
            tmp_file = None
            try:
                if inner is not None:  # zip에서 영상 하나만 꺼냄
                    z = open_zips.get(src) or open_zips.setdefault(src, zipfile.ZipFile(src))
                    tmp_file = os.path.join(tmp_root, video)
                    with z.open(inner) as fi, open(tmp_file, "wb") as fo:
                        shutil.copyfileobj(fi, fo, 16 << 20)
                    path = tmp_file
                else:
                    path = src
                args.viz_this = n_viz < args.viz
                res, viz = extract_video(path, d, args, ex)
                tmp_cache = cache + ".tmp.npz"
                np.savez_compressed(tmp_cache, tag=tag, video=video, source=os.path.basename(src), **res)
                os.replace(tmp_cache, cache)  # 다 쓴 뒤에만 이름을 바꿈 → 중간에 멈춰도 반쯤 쓴 캐시가 남지 않음
                if viz:
                    draw_overlay(viz, args.kp_thr, os.path.join(args.out, "viz", os.path.splitext(name)[0] + ".jpg"))
                    n_viz += 1
                failed.pop(video, None)
                warns = length_warnings(res["n_video"], res["fps"], res["n_label"], args.label_fps)
                if warns:
                    warned[video] = {"video": video, "clip": name, "warning": " · ".join(warns),
                                     "time": time.strftime("%Y-%m-%d %H:%M:%S")}
                    print(f"  경고 {video}: {' · '.join(warns)}", flush=True)
                else:
                    warned.pop(video, None)
                m = Counter(res["match"].tolist())
                has_gt = m[1] + m[2]
                el = time.time() - t0
                done_sec = time.time() - t_start
                print(f"[{i}/{len(todo)}] {video}  {len(res['frames'])}프레임 {el:.0f}초 · 짝지음 {m[1]}/{has_gt}"
                      f" ({m[1] / max(has_gt, 1):.0%}) · 남은 클립 예상 {done_sec / i * (len(todo) - i) / 60:.0f}분", flush=True)
            except Exception as e:  # 한 클립이 실패해도 나머지는 계속
                failed[video] = {"video": video, "source": src, "error": f"{type(e).__name__}: {e}",
                                 "time": time.strftime("%Y-%m-%d %H:%M:%S")}
                print(f"[{i}/{len(todo)}] {video}  실패: {type(e).__name__}: {e}", flush=True)
            finally:
                if tmp_file and os.path.exists(tmp_file):
                    os.remove(tmp_file)
                with open(fail_path, "w", newline="", encoding="utf-8-sig") as f:
                    w = csv.DictWriter(f, fieldnames=["video", "source", "error", "time"])
                    w.writeheader()
                    w.writerows(failed.values())
                with open(warn_path, "w", newline="", encoding="utf-8-sig") as f:
                    w = csv.DictWriter(f, fieldnames=["video", "clip", "warning", "time"])
                    w.writeheader()
                    w.writerows(warned.values())
    finally:
        for z in open_zips.values():
            z.close()
        if not args.tmp:
            shutil.rmtree(tmp_root, ignore_errors=True)
    print(f"끝. 실패 {len(failed)}개 ({fail_path})" if failed else "끝. 실패 없음")
    if warned:
        print(f"길이·fps 경고 {len(warned)}개 ({warn_path}) — 차이가 큰 클립은 viz로 확인 후 사용")


# ───────────────────────── 3) build ─────────────────────────

def cmd_build(args):
    labels, skipped = load_labels(args.labels, args.code)
    meta_ref, ref_counts = read_ref(args.ref)
    assign = meta_ref["group_split"]
    fine_classes = list(FINE_NAMES.keys())
    st = args.fps_step
    clips, no_cache, bad_tag, match_tot, tags = [], [], [], Counter(), Counter()
    legacy, len_mismatch = [], []
    for name, d in labels.items():  # prepare_door_dataset과 같은 순서 (zip 읽는 순서)
        cache = cache_path(args.out, name)
        if not os.path.exists(cache):
            no_cache.append(name)
            continue
        c = np.load(cache)
        ok, is_legacy = tag_usable(c["tag"], cache_f0(c))
        if not ok:
            bad_tag.append(name)
            continue
        tags[VERSION + "|" + str(c["tag"]).partition("|")[2]] += 1  # 버전만 다른 v1은 같은 설정으로 셈
        if is_legacy:
            legacy.append(name)
            # v1 캐시는 extract 때 길이 경고가 없었으므로 여기서 프레임 수만 확인 (fps는 v1에 없음)
            if "n_video" in c.files and abs(int(c["n_video"]) - len(d["coarse"])) > LEN_WARN_FRAMES:
                len_mismatch.append(f"{name} (영상 {int(c['n_video'])} / 라벨 {len(d['coarse'])})")
        place, group = clip_group(name, d["md"])
        if group not in assign:
            sys.exit(f"{name}의 건물 {group}이 --ref meta.json group_split에 없어요")
        n = len(d["coarse"])
        kp = np.full((n, 16, 2), np.nan, np.float32)
        fr = c["frames"]
        sel = fr < n
        kp[fr[sel], :15] = np.stack([coco_to_15(k, args.kp_thr)[:15] for k in c["raw_coco17"][sel]]) / c["scale"]  # 라벨 좌표계로
        kp[:, 15] = d["kp"][:, 15]  # 도어락은 라벨 좌표 그대로
        match_tot.update(c["match"].tolist())
        k2, coarse, fine = kp[::st], d["coarse"][::st], d["fine"][::st]
        kp_i, conf = interpolate(k2, args.max_gap)
        wins = make_windows(kp_i, conf, coarse, fine, args.win, args.stride, args.purity)
        if wins:
            clips.append((name, group, place, d["md"].get("Day_night", "?"), wins))
        else:
            skipped["유효 구간 없음"] += 1

    os.makedirs(args.out, exist_ok=True)
    summary, compare = {}, []
    ref_sum = meta_ref.get("summary", {})
    for split in ("train", "val", "test"):
        X, y, yf, cl, gr, dns, pls, starts = [], [], [], [], [], [], [], []
        for name, group, place, dn, wins in clips:
            if assign[group] != split:
                continue
            for s, x, cc, f in wins:
                X.append(x); y.append(cc); yf.append(fine_classes.index(f))
                cl.append(name); gr.append(group); dns.append(dn); pls.append(place); starts.append(s * st)
        # 같은 클립만 놓고 data_door 구간 수와 비교 (캐시가 일부만 있어도 공정하게)
        ref_same = sum(v for k, v in ref_counts.items()
                       if k in labels and assign.get(clip_group(k, labels[k]["md"])[1]) == split
                       and k not in no_cache and k not in bad_tag)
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
            "야간 구간 비율": round(sum(1 for v in dns if v == "night") / len(dns), 3),
        }
        compare.append((split, len(y), ref_same, len(set(cl)), ref_sum.get(split, {}).get("구간 수")))
        print(f"[{split}] {summary[split]}")
    print("\n분할 | YOLO 구간 | 같은 클립의 data_door 구간 | 비율 | YOLO 클립 | data_door 전체 구간")
    for split, ny, nr, nc, nall in compare:
        print(f"{split:5} | {ny:9} | {nr:26} | {ny / max(nr, 1):.2f} | {nc:9} | {nall}")
    tot = sum(match_tot.values())
    has_gt = match_tot[1] + match_tot[2]
    print(f"\n짝짓기: 정답 사람 있는 프레임 {has_gt}개 중 {match_tot[1]}개 ({match_tot[1] / max(has_gt, 1):.1%}) YOLO와 짝지음, "
          f"처리 프레임 {tot}개")
    if no_cache:
        print(f"캐시가 없어 뺀 클립 {len(no_cache)}개 (extract를 아직 안 돌린 zip)")
    if bad_tag:
        print(f"다른 버전 캐시라 뺀 클립 {len(bad_tag)}개 → extract를 다시 돌리세요")
    if legacy:
        print(f"v1 캐시 중 f0 = 0(seek 안 씀)이라 그대로 쓴 클립 {len(legacy)}개")
    if len_mismatch:
        print(f"주의: 그중 영상·라벨 프레임 수가 다른 클립 {len(len_mismatch)}개: {len_mismatch[:5]}")
    if len(tags) > 1:  # 같은 데이터에 검출 설정이 섞이면 학습 데이터가 고르지 않음
        print(f"주의: 캐시의 추출 설정이 {len(tags)}가지 섞여 있어요 → meta.json extract_settings 확인")
    extract_settings = [dict(zip(TAG_FIELDS, t.split("|")), clips=n) for t, n in tags.most_common()]
    meta = {"config": {k: v for k, v in vars(args).items() if k != "func"}, "joint_source": "yolo",
            "joints": JOINTS, "coarse_classes": COARSE_NAMES, "fine_classes": fine_classes, "fine_names": FINE_NAMES,
            "summary": summary, "group_split": assign, "skipped": dict(skipped),
            "match": {MATCH_NAMES[k]: int(v) for k, v in sorted(match_tot.items())},
            "no_cache_clips": no_cache, "old_cache_clips": bad_tag, "extract_settings": extract_settings,
            "v1_f0_zero_clips": legacy, "v1_length_mismatch": len_mismatch,
            "ref": {"path": os.path.abspath(args.ref), "summary": ref_sum}}
    with open(os.path.join(args.out, "meta.json"), "w", encoding="utf-8") as fp:
        json.dump(meta, fp, ensure_ascii=False, indent=2)
    print("저장 완료:", os.path.abspath(args.out))


# ───────────────────────── main ─────────────────────────

def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)

    def common(p):
        p.add_argument("--labels", required=True, help="AIHub 515 라벨 zip(TL11~15, VL11~15) 또는 json이 있는 폴더")
        p.add_argument("--out", default="runs/door_yolo")
        p.add_argument("--code", default="C021", help="범죄유형 코드 (C021 = 주거침입-문)")
        p.add_argument("--fps-step", type=int, default=2, help="data_door와 같게 (30fps → 15fps)")
        p.add_argument("--win", type=int, default=48)

    p = sub.add_parser("list", help="필요한 영상 목록 CSV")
    common(p)
    p.add_argument("--ref", default="", help="기존 data_door 폴더 (meta.json·npz) → 분할·실제 사용 여부 표시")
    p.set_defaults(func=cmd_list)

    p = sub.add_parser("extract", help="영상 폴더·zip 단위로 YOLO 관절 추출 (이어서 하기 지원)")
    common(p)
    p.add_argument("--videos", nargs="+", required=True, help="원천 영상 zip(TS*/VS*) 또는 폴더. 여러 개 가능")
    p.add_argument("--tmp", default="", help="zip에서 영상을 잠시 꺼내 둘 폴더 (기본: 시스템 임시 폴더)")
    p.add_argument("--device", default="cpu", help="cpu / cuda / 0")
    # 검출 설정: 기본값(None)이면 inference/settings.yaml detector 값 (없으면 DETECTOR_FALLBACK)
    p.add_argument("--det-model", default=None)
    p.add_argument("--pose-model", default=None)
    p.add_argument("--det-imgsz", type=int, default=None)
    p.add_argument("--pose-imgsz", type=int, default=None)
    p.add_argument("--det-conf", type=float, default=None)
    p.add_argument("--kp-thr", type=float, default=None, help="그림용 (build에서 다시 적용)")
    p.add_argument("--pad", type=float, default=None)
    p.add_argument("--track-memory", type=int, default=None)
    p.add_argument("--track-gate", type=float, default=None)
    p.add_argument("--seek", action="store_true",
                   help="라벨 구간 앞으로 바로 이동 (빠르지만 mp4는 키프레임 단위라 위치를 확인하고, 다르면 처음부터 읽음)")
    p.add_argument("--label-fps", type=float, default=30.0, help="라벨 fps (영상 fps가 다르면 warnings.csv에 남김)")
    p.add_argument("--match-iou", type=float, default=0.3, help="정답 사람 박스와 이 IoU 이상인 검출만 짝지음")
    p.add_argument("--gt-pad", type=float, default=0.1, help="정답 관절 박스를 가로·세로 이 비율만큼 넓힘 (머리끝·발끝)")
    p.add_argument("--when-no-gt", choices=["missing", "track"], default="missing")
    p.add_argument("--viz", type=int, default=10, help="정답·YOLO 관절을 겹쳐 그릴 클립 수")
    p.add_argument("--force", action="store_true", help="캐시가 있어도 다시 추출")
    p.add_argument("--limit-clips", type=int, default=0, help="시험용: 이번 실행에서 N개만")
    p.set_defaults(func=cmd_extract)

    p = sub.add_parser("build", help="캐시 → train/val/test.npz")
    common(p)
    p.add_argument("--ref", required=True, help="기존 data_door 폴더 (분할을 그대로 씀)")
    p.add_argument("--stride", type=int, default=16, help="data_door와 같게")
    p.add_argument("--purity", type=float, default=0.8)
    p.add_argument("--max-gap", type=int, default=8)
    p.add_argument("--kp-thr", type=float, default=None,
                   help="이보다 낮은 YOLO 관절 신뢰도는 결측 (기본: settings.yaml detector.kp_thr, 추론과 같게)")
    p.set_defaults(func=cmd_build)

    args = ap.parse_args()
    det, args.detector_source = detector_defaults()
    for k, v in det.items():  # 명령줄에서 안 준 검출 설정만 채움
        if hasattr(args, k) and getattr(args, k) is None:
            setattr(args, k, v)
    args.func(args)


if __name__ == "__main__":
    main()
