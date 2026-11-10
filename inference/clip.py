"""AI-7: 이벤트 클립 자르기 (contracts 3.3, D-05 생성 규칙 4)

- 구간: 감지 시작 5초 전부터 마지막 감지 5초 후까지. 영상 처음·끝을 넘으면 그 안으로 자른다
- 형식: MP4 H.264(yuv420p), 긴 변 1280px 이하, 15fps, -movflags +faststart(브라우저에서 바로 재생), 소리 없음
- 녹화 영상을 CCTV처럼 재생하는 시연(D-14)이라 원본 파일에서 자른다. 실제 카메라 스트림이면 녹화 버퍼가 필요하다(Should 이후)
- 50MB를 넘으면 백엔드가 413을 주므로 미리 확인해 로그를 남긴다
"""
import os
import shutil
import subprocess

PAD_SEC = 5.0
MAX_BYTES = 50 * 1024 * 1024
LONG_SIDE = 1280


def ffmpeg_path():
    path = shutil.which("ffmpeg")
    if not path:
        raise SystemExit("ffmpeg가 필요해요 (클립 자르기). 설치하거나 --no-clip으로 실행하세요")
    return path


def scale_filter(width, height):
    """긴 변을 1280px 이하로, 짝수 크기로 (H.264 yuv420p는 짝수만)"""
    if max(width, height) <= LONG_SIDE:
        return "scale=trunc(iw/2)*2:trunc(ih/2)*2"
    return f"scale={LONG_SIDE}:-2" if width >= height else f"scale=-2:{LONG_SIDE}"


def clip_range(start_sec, end_sec, duration_sec):
    """(클립 시작, 클립 끝) 영상 안 초"""
    a = max(0.0, start_sec - PAD_SEC)
    b = end_sec + PAD_SEC
    if duration_sec:
        b = min(b, duration_sec)
    return a, max(b, a + 0.1)


def cut_clip(src, out_path, start_sec, end_sec, duration_sec, width, height, fps=15):
    """→ (클립 시작 초, 클립 끝 초, 파일 크기). 실패하면 RuntimeError"""
    a, b = clip_range(start_sec, end_sec, duration_sec)
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    cmd = [ffmpeg_path(), "-y", "-loglevel", "error", "-ss", f"{a:.3f}", "-i", src, "-t", f"{b - a:.3f}",
           "-vf", f"{scale_filter(width, height)},fps={fps}", "-c:v", "libx264", "-preset", "veryfast",
           "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-an", out_path]
    res = subprocess.run(cmd, capture_output=True, text=True)
    if res.returncode != 0 or not os.path.exists(out_path):
        raise RuntimeError(f"ffmpeg 실패: {res.stderr.strip()[:300]}")
    size = os.path.getsize(out_path)
    if size > MAX_BYTES:
        raise RuntimeError(f"클립이 50MB를 넘어요({size / 1e6:.1f}MB): {out_path}")
    return a, b, size
