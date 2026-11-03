"""AI-6 실시간 추론 파이프라인: 영상 → 검출·추적 → 포즈 → 분류 → 경보 규칙 → 이벤트 (D-05)

지금 구현된 단계 (11/3)
  0. 설정(settings.yaml)과 카메라 설정(config/<camera_id>.json, contracts 3.4 형식) 읽기
  1. 영상 읽기(15fps로 맞춤)와 1초 단위 밝기 → light.csv
다음 단계: 2 검출·추적·포즈와 영역 판정, 3 구간 버퍼·정규화, 4 분류 → windows.csv, 5 경보·병합 → events.csv

사용법 (레포 루트에서)
  # COM-5 영상 폴더 전체. 파일명의 장소(P1~P5)로 config/com5-P1.json 등을 고름
  python inference/pipeline.py --videos <COM5 폴더> --out runs_ai6/com5
  # 영상 하나, 카메라 설정 직접 지정
  python inference/pipeline.py --videos <영상.mp4> --camera-config inference/config/com5-P1.json --out runs_ai6/test

출력 (--out 폴더)
  light.csv   : video, sec, brightness  (영상 전체, bin_sec 간격 평균 밝기 0~255)
  run.json    : 실행 설정과 영상별 정보(원본 fps·해상도·길이·15fps 프레임 수)
"""
import argparse
import csv
import json
import os
import re
import sys
import time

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


def process_video(path, cam_cfg, settings, out_dir):
    name = os.path.basename(path)
    reader = VideoReader(path, settings["video"]["target_fps"])
    light = LightMeter(settings["light"]["bin_sec"])
    n = 0
    t0 = time.time()
    for t, _i, frame in reader.frames():
        light.add(t, frame)
        # TODO 2단계: 검출·추적·포즈, 영역 판정
        n += 1
    write_csv(os.path.join(out_dir, "light.csv"), light.rows(name), ["video", "sec", "brightness"])
    info = {"video": name, "camera_id": cam_cfg["camera_id"], "src_fps": round(reader.src_fps, 3),
            "size": [reader.width, reader.height], "duration_sec": round(reader.duration_sec, 2),
            "frames_15fps": n, "elapsed_sec": round(time.time() - t0, 1)}
    print(f"  {name}: {info['src_fps']}fps {reader.width}x{reader.height} {info['duration_sec']}초 "
          f"→ {n}프레임 ({info['elapsed_sec']}초 걸림)")
    return info


def main():
    ap = argparse.ArgumentParser(description="AI-6 추론 파이프라인")
    ap.add_argument("--videos", nargs="+", required=True, help="영상 파일 또는 폴더 (하위 폴더 포함)")
    ap.add_argument("--out", required=True, help="출력 폴더")
    ap.add_argument("--settings", default=os.path.join(HERE, "settings.yaml"))
    ap.add_argument("--config-dir", default=os.path.join(HERE, "config"), help="카메라 설정 폴더")
    ap.add_argument("--camera-config", default="", help="모든 영상에 이 카메라 설정 사용")
    ap.add_argument("--limit", type=int, default=0, help="앞에서 N개 영상만 (시험용)")
    args = ap.parse_args()

    settings = load_settings(args.settings)
    videos = find_videos(args.videos)
    if args.limit:
        videos = videos[:args.limit]
    if not videos:
        raise SystemExit("영상이 없습니다")
    os.makedirs(args.out, exist_ok=True)
    for f in ("light.csv",):
        p = os.path.join(args.out, f)
        if os.path.exists(p):
            os.remove(p)  # 다시 실행하면 새로 씀

    print(f"영상 {len(videos)}개 → {os.path.abspath(args.out)}")
    infos = []
    for k, v in enumerate(videos, 1):
        cfg_path = camera_config_for(v, args)
        cfg = load_camera_config(cfg_path)
        print(f"[{k}/{len(videos)}] 카메라 설정 {os.path.basename(cfg_path)}")
        infos.append(process_video(v, cfg, settings, args.out))

    with open(os.path.join(args.out, "run.json"), "w", encoding="utf-8") as f:
        json.dump({"settings": settings, "args": vars(args), "videos": infos}, f, ensure_ascii=False, indent=2)
    print("완료:", os.path.abspath(args.out))


if __name__ == "__main__":
    main()
