#!/usr/bin/env python3
r"""
영상을 1080p로 줄이기 — 프레임 수·fps는 원본 그대로 유지하고, 변환 후 자동 검증
원본은 지우지 않습니다. 결과가 모두 OK인 걸 확인한 뒤 직접 정리하세요.

준비 (한 번만)
  pip install imageio-ffmpeg opencv-python      # ffmpeg가 함께 설치됨

사용법
  python downscale.py C:\p_project\place08 C:\p_project\place08_1080p
  python downscale.py C:\p_project\place08 C:\p_project\place08_1080p --height 720

- xml 파일은 그대로 복사합니다. xml 좌표는 원본(4K) 기준이므로,
  줄인 영상에 쓸 때는 결과 폴더의 SCALE.txt에 적힌 배율을 곱하세요.
- 이미 변환된 파일은 건너뜁니다 (중간에 끊겨도 다시 실행하면 이어서 진행).
"""
import argparse
import glob
import os
import shutil
import subprocess
import sys

import cv2


def find_ffmpeg():
    exe = shutil.which("ffmpeg")
    if exe:
        return exe
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except ImportError:
        sys.exit("ffmpeg가 없습니다. 먼저 실행하세요:  pip install imageio-ffmpeg")


def info(path):
    cap = cv2.VideoCapture(path)
    n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    fps = cap.get(cv2.CAP_PROP_FPS)
    w, h = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)), int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    cap.release()
    return n, fps, w, h


def convert(ffmpeg, src, dst, height):
    base = [ffmpeg, "-y", "-loglevel", "error", "-i", src, "-vf", f"scale=-2:{height}",
            "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p", "-an"]
    tmp = dst + ".part.mp4"
    # 프레임을 버리거나 복제하지 않도록 (ffmpeg 버전에 따라 옵션 이름이 다름)
    for sync in (["-fps_mode", "passthrough"], ["-vsync", "0"]):
        r = subprocess.run(base + sync + [tmp], capture_output=True, text=True)
        if r.returncode == 0:
            os.replace(tmp, dst)
            return None
    if os.path.exists(tmp):
        os.remove(tmp)
    return r.stderr.strip()[-300:]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src", help="원본 영상 폴더")
    ap.add_argument("dst", help="결과 폴더")
    ap.add_argument("--height", type=int, default=1080, help="세로 해상도 (기본 1080)")
    args = ap.parse_args()

    ffmpeg = find_ffmpeg()
    os.makedirs(args.dst, exist_ok=True)
    videos = sorted(glob.glob(os.path.join(args.src, "*.mp4")))
    if not videos:
        sys.exit(f"mp4가 없습니다: {args.src}")

    scales, bad = set(), []
    for k, src in enumerate(videos, 1):
        name = os.path.basename(src)
        dst = os.path.join(args.dst, name)
        n0, fps0, w0, h0 = info(src)
        scales.add(1.0 if h0 and h0 <= args.height else (round(args.height / h0, 4) if h0 else None))

        if h0 and h0 <= args.height:
            shutil.copy2(src, dst)
            note = "원본이 이미 작아서 복사만 함"
        elif os.path.exists(dst) and info(dst)[0] == n0:
            note = "이미 변환됨, 건너뜀"
        else:
            err = convert(ffmpeg, src, dst, args.height)
            if err:
                bad.append(name)
                print(f"[{k}/{len(videos)}] 실패 {name}: {err}")
                continue
            note = ""

        n1, fps1, w1, h1 = info(dst)
        ok = n1 == n0 and abs(fps1 - fps0) < 0.01
        if not ok:
            bad.append(name)
        mb0, mb1 = os.path.getsize(src) / 1e6, os.path.getsize(dst) / 1e6
        print(f"[{k}/{len(videos)}] {'OK ' if ok else '확인'} {name}  "
              f"{w0}x{h0}→{w1}x{h1}  프레임 {n0}→{n1}  fps {fps0:.2f}→{fps1:.2f}  "
              f"{mb0:.0f}MB→{mb1:.0f}MB {note}")

    for x in glob.glob(os.path.join(args.src, "*.xml")):
        shutil.copy2(x, args.dst)

    scales.discard(None)
    with open(os.path.join(args.dst, "SCALE.txt"), "w", encoding="utf-8") as f:
        f.write(f"원본 폴더: {os.path.abspath(args.src)}\n")
        f.write(f"세로 {args.height}px로 축소. 좌표 배율(원본 좌표 x 배율 = 이 폴더 영상 좌표): "
                f"{', '.join(str(s) for s in sorted(scales))}\n")
        f.write("xml 좌표는 원본 기준입니다. 프레임 번호와 fps는 원본과 같습니다.\n")

    print()
    if bad:
        print(f"확인 필요 {len(bad)}개 — 원본을 지우지 마세요: {bad}")
    else:
        print(f"전부 OK ({len(videos)}개). 프레임 수·fps가 원본과 같습니다. 좌표 배율은 SCALE.txt 참고.")


if __name__ == "__main__":
    main()
