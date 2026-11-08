"""AI-6 실시간 추론 파이프라인: 영상 → 검출·추적 → 포즈 → 분류 → 경보 규칙 → 이벤트 (D-05)

지금 구현된 단계 (11/3)
  0. 설정(settings.yaml)과 카메라 설정(config/<camera_id>.json, contracts 3.4 형식) 읽기
  1. 영상 읽기(15fps로 맞춤)와 1초 단위 밝기 → light.csv
  2. 사람 검출·추적·포즈(extract_pose.PoseExtractor 그대로), 감시영역 판정, 도어락 점 → poses/<영상>.npz
  3. 48프레임 구간·정규화(prepare_door_dataset 그대로, 보간은 구간 안에서만)
  4. 통합 4클래스 GRU 분류 → windows.csv
  5. 경보 규칙(AI-5 초깃값)과 이벤트 병합(D-05) → events.csv

사용법 (레포 루트에서)
  # COM-5 영상 폴더 전체. 파일명의 장소(P1~P5)로 config/com5-P1.json 등을 고름
  python inference/pipeline.py --videos <COM5 폴더> --out runs_ai6/com5
  # 영상 하나, 카메라 설정 직접 지정
  python inference/pipeline.py --videos <영상.mp4> --camera-config inference/config/com5-P1.json --out runs_ai6/test

출력 (--out 폴더)
  light.csv   : video, sec, brightness  (영상 전체, bin_sec 간격 평균 밝기 0~255)
  poses/<영상>.npz : 15fps 프레임별 t(초), frame(원본 프레임 번호), kp(16,2 픽셀, NaN=결측), box(4), zone(영역 id, ""=없음)
  windows.csv : video, track_id, start_sec, end_sec, start_frame, zone_id, p_normal, p_symptom, p_intrusion, p_climb, model_version
  events.csv  : video, event_id, zone_id, level, action, start_sec, end_sec, max_prob, alert_sec, n_windows, camera_id, model_version
                (alert_sec = 실시간이었다면 알림 POST가 나갔을 시각, 탐지 지연 계산용)
  viz/<영상>.jpg   : --viz일 때 사람이 잡힌 프레임 6장에 관절·영역을 그린 확인용 그림
  run.json    : 실행 설정과 영상별 정보(원본 fps·해상도·길이·15fps 프레임 수, 사람 없는 비율, 추적 통계)
"""
import argparse
import csv
import json
import os
import re
import sys
import time

import numpy as np
import yaml

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from video_io import LightMeter, VideoReader  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
VIDEO_EXTS = (".mp4", ".mov", ".avi", ".mkv")


def load_settings(path):
    with open(path, encoding="utf-8") as f:
        return yaml.safe_load(f)


def load_camera_config(path):
    """contracts 3.4 형식 JSON. 좌표는 0~1, door_lock_point는 null 가능"""
    with open(path, encoding="utf-8") as f:
        cfg = json.load(f)
    for z in cfg.get("zones", []):
        r = z["rect"]
        if not all(0 <= r[k] <= 1 for k in ("x", "y", "width", "height")):
            raise ValueError(f"{path} {z['zone_id']}: rect 좌표는 0~1이어야 합니다")
    return cfg


def find_videos(paths):
    out = []
    for p in paths:
        if os.path.isdir(p):
            for root, _, files in os.walk(p):
                out += [os.path.join(root, f) for f in files if f.lower().endswith(VIDEO_EXTS)]
        elif p.lower().endswith(VIDEO_EXTS):
            out.append(p)
    # NG 파일은 평가에 쓰지 않음 (COM-5 가이드 9장)
    return sorted(v for v in out if "_NG" not in os.path.basename(v))


COM5_RE = re.compile(r"COM5_(P\d)_", re.I)


def camera_config_for(video, args):
    if args.camera_config:
        return args.camera_config
    m = COM5_RE.search(os.path.basename(video))
    if not m:
        raise SystemExit(f"카메라 설정을 고를 수 없습니다(파일명에 COM5_P? 없음): {video}  → --camera-config로 지정")
    return os.path.join(args.config_dir, f"com5-{m.group(1).upper()}.json")


def write_csv(path, rows, fields):
    new = not os.path.exists(path)
    with open(path, "a", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        if new:
            w.writeheader()
        w.writerows(rows)


def process_video(path, cam_cfg, settings, out_dir, perception, classifier=None, viz=False):
    name = os.path.basename(path)
    reader = VideoReader(path, settings["video"]["target_fps"])
    light = LightMeter(settings["light"]["bin_sec"])
    from perception import zone_rects_px
    zones = zone_rects_px(cam_cfg, reader.width, reader.height)
    perception.reset(zones)
    ts, fis, kps, boxes, zids = [], [], [], [], []
    keep = []  # viz용 (프레임, kp, box) 몇 장
    t0 = time.time()
    for t, i, frame in reader.frames():
        light.add(t, frame)
        kp, box, zone = perception(frame, zones)
        ts.append(t); fis.append(i); kps.append(kp)
        boxes.append(box if box is not None else (np.nan,) * 4)
        zids.append(zone["zone_id"] if zone else "")
        if viz and box is not None:
            keep.append((frame, kp, box))
            if len(keep) > 60:
                keep = keep[::2]  # 메모리 제한: 고르게 솎아냄
    n = len(ts)
    write_csv(os.path.join(out_dir, "light.csv"), light.rows(name), ["video", "sec", "brightness"])
    os.makedirs(os.path.join(out_dir, "poses"), exist_ok=True)
    kp_arr = np.array(kps, dtype=np.float32).reshape(-1, 16, 2)
    np.savez_compressed(os.path.join(out_dir, "poses", os.path.splitext(name)[0] + ".npz"),
                        t=np.array(ts), frame=np.array(fis), kp=kp_arr,
                        box=np.array(boxes, dtype=np.float32).reshape(-1, 4), zone=np.array(zids))
    no_person = float(np.isnan(kp_arr[:, :15, 0]).all(1).mean()) if n else 0.0
    in_zone = float(np.mean([z != "" for z in zids])) if n else 0.0
    if viz and keep:
        draw_viz(keep, zones, os.path.join(out_dir, "viz", os.path.splitext(name)[0] + ".jpg"))
    n_win, n_ev = 0, 0
    if classifier is not None:
        from classifier import WINDOW_FIELDS, build_windows, window_rows
        w = settings["window"]
        wins = build_windows(kp_arr, w["size"], w["stride"], w["max_gap"])
        probs = classifier(np.stack([x for _, x in wins]) if wins else np.zeros((0,)))
        poses = {"t": np.array(ts), "frame": np.array(fis), "zone": np.array(zids)}
        wrows = window_rows(name, poses, wins, probs, classifier.version)
        write_csv(os.path.join(out_dir, "windows.csv"), wrows, WINDOW_FIELDS)
        n_win = len(wins)
        from alarm import EVENT_FIELDS, detect_events
        events = detect_events(wrows, settings["alarm"], name, cam_cfg["camera_id"], classifier.version)
        write_csv(os.path.join(out_dir, "events.csv"), events, EVENT_FIELDS)
        n_ev = len(events)
    el = time.time() - t0
    info = {"video": name, "camera_id": cam_cfg["camera_id"], "src_fps": round(reader.src_fps, 3),
            "size": [reader.width, reader.height], "duration_sec": round(reader.duration_sec, 2),
            "frames_15fps": n, "windows": n_win, "events": n_ev, "no_person": round(no_person, 3), "in_zone": round(in_zone, 3),
            "tracking": perception.stats, "elapsed_sec": round(el, 1),
            "speed_x_realtime": round(reader.duration_sec / el, 2) if el else None}
    print(f"  {name}: {info['src_fps']}fps {reader.width}x{reader.height} {info['duration_sec']}초 → {n}프레임 | "
          f"판정 구간 {n_win} 이벤트 {n_ev} | 사람 없음 {no_person:.0%} 영역 안 {in_zone:.0%} | 추적 {info['tracking']} | "
          f"{el:.1f}초 걸림 (실시간의 {info['speed_x_realtime']}배)")
    return info


EDGES = [(0, 1), (1, 2), (2, 3), (3, 4), (1, 5), (5, 6), (6, 7), (1, 8), (8, 9), (9, 10), (10, 11),
         (8, 12), (12, 13), (13, 14)]


def draw_viz(keep, zones, path):
    """사람이 잡힌 프레임 6장: 관절(파랑), 사람 박스(초록), 발 위치(빨강), 감시영역(노랑), 도어락(분홍)"""
    import cv2
    pick = [keep[i] for i in np.linspace(0, len(keep) - 1, min(6, len(keep))).astype(int)]
    tiles = []
    for frame, kp, box in pick:
        img = frame.copy()
        for z in zones:
            x1, y1, x2, y2 = map(int, z["box"])
            cv2.rectangle(img, (x1, y1), (x2, y2), (0, 220, 255), 3)
            if z["door"]:
                cv2.circle(img, tuple(map(int, z["door"])), 12, (200, 0, 255), -1)
        cv2.rectangle(img, (int(box[0]), int(box[1])), (int(box[2]), int(box[3])), (0, 200, 0), 2)
        cv2.circle(img, (int((box[0] + box[2]) / 2), int(box[3])), 10, (0, 0, 255), -1)
        for a, b in EDGES:
            if not (np.isnan(kp[a, 0]) or np.isnan(kp[b, 0])):
                cv2.line(img, tuple(map(int, kp[a])), tuple(map(int, kp[b])), (255, 160, 0), 4)
        h, w = img.shape[:2]
        tiles.append(cv2.resize(img, (640, int(h * 640 / w))))
    while len(tiles) < 6:
        tiles.append(np.zeros_like(tiles[0]))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    cv2.imwrite(path, np.vstack([np.hstack(tiles[:3]), np.hstack(tiles[3:])]))


def main():
    ap = argparse.ArgumentParser(description="AI-6 추론 파이프라인")
    ap.add_argument("--videos", nargs="+", required=True, help="영상 파일 또는 폴더 (하위 폴더 포함)")
    ap.add_argument("--out", required=True, help="출력 폴더")
    ap.add_argument("--settings", default=os.path.join(HERE, "settings.yaml"))
    ap.add_argument("--config-dir", default=os.path.join(HERE, "config"), help="카메라 설정 폴더")
    ap.add_argument("--camera-config", default="", help="모든 영상에 이 카메라 설정 사용")
    ap.add_argument("--limit", type=int, default=0, help="앞에서 N개 영상만 (시험용)")
    ap.add_argument("--viz", action="store_true", help="영상마다 관절·영역 확인 그림 저장 (viz/)")
    ap.add_argument("--model", default="", help="모델 체크포인트 (settings.yaml의 model.checkpoint 대신)")
    ap.add_argument("--no-model", action="store_true", help="분류 없이 2단계까지만 (관절 확인용)")
    args = ap.parse_args()

    settings = load_settings(args.settings)
    videos = find_videos(args.videos)
    if args.limit:
        videos = videos[:args.limit]
    if not videos:
        raise SystemExit("영상이 없습니다")
    os.makedirs(args.out, exist_ok=True)
    for f in ("light.csv", "windows.csv", "events.csv"):
        p = os.path.join(args.out, f)
        if os.path.exists(p):
            os.remove(p)  # 다시 실행하면 새로 씀

    from perception import Perception
    perception = Perception(settings["detector"])  # 모델은 한 번만 불러옴
    classifier = None
    if not args.no_model:
        from classifier import Classifier
        mcfg = dict(settings["model"])
        if args.model:
            mcfg["checkpoint"] = args.model
        root = os.path.join(HERE, "..")
        if not os.path.isabs(mcfg["checkpoint"]) and not os.path.exists(mcfg["checkpoint"]):
            mcfg["checkpoint"] = os.path.join(root, mcfg["checkpoint"])
        if not os.path.exists(mcfg["checkpoint"]):
            raise SystemExit(f"모델 파일이 없습니다: {mcfg['checkpoint']}  (--model로 지정하거나 --no-model)")
        classifier = Classifier(mcfg, settings["detector"]["device"])
        print(f"분류 모델: {mcfg['checkpoint']} ({classifier.version}, {classifier.device})")
    print(f"영상 {len(videos)}개 → {os.path.abspath(args.out)}")
    infos = []
    for k, v in enumerate(videos, 1):
        cfg_path = camera_config_for(v, args)
        cfg = load_camera_config(cfg_path)
        print(f"[{k}/{len(videos)}] 카메라 설정 {os.path.basename(cfg_path)}")
        try:
            infos.append(process_video(v, cfg, settings, args.out, perception, classifier, args.viz))
        except Exception as e:  # 영상 하나가 깨져도 나머지는 계속 (밤새 배치용)
            print(f"  [실패] {os.path.basename(v)}: {type(e).__name__}: {e}")
            infos.append({"video": os.path.basename(v), "error": f"{type(e).__name__}: {e}"})

    with open(os.path.join(args.out, "run.json"), "w", encoding="utf-8") as f:
        json.dump({"settings": settings, "args": vars(args), "videos": infos}, f, ensure_ascii=False, indent=2)
    failed = [i["video"] for i in infos if "error" in i]
    print("완료:", os.path.abspath(args.out), f"| 실패 {len(failed)}개 {failed}" if failed else "")


if __name__ == "__main__":
    main()
