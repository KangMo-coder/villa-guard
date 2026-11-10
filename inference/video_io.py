"""영상 읽기: 원본 fps와 관계없이 target_fps로 프레임을 뽑고, 1초 단위 평균 밝기를 모은다 (AI-6 1단계).

- 프레임 선택은 시간 기준이다. 30fps면 2프레임마다, 60fps면 4프레임마다 1장이 나온다.
  아이폰 영상처럼 fps가 29.97이거나 조금씩 흔들려도 15fps 간격이 유지된다.
- 밝기는 뽑힌 프레임을 작게 줄인 흑백 평균(0~255)이다. 센서등 켜짐·꺼짐 판단용(light.csv).
"""
import cv2
import numpy as np


class VideoReader:
    def __init__(self, path, target_fps=15.0):
        self.path = path
        self.cap = cv2.VideoCapture(path)
        if not self.cap.isOpened():
            raise IOError(f"영상을 열 수 없습니다: {path}")
        self.src_fps = self.cap.get(cv2.CAP_PROP_FPS) or 30.0
        self.n_src = int(self.cap.get(cv2.CAP_PROP_FRAME_COUNT))
        self.width = int(self.cap.get(cv2.CAP_PROP_FRAME_WIDTH))
        self.height = int(self.cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
        self.target_fps = float(target_fps)

    @property
    def duration_sec(self):
        return self.n_src / self.src_fps if self.src_fps else 0.0

    def frames(self):
        """(t_sec, src_frame_index, frame BGR)를 target_fps 간격으로 내보낸다."""
        step = 1.0 / self.target_fps
        next_t = 0.0
        i = 0
        while True:
            ok, frame = self.cap.read()
            if not ok:
                break
            t = i / self.src_fps
            if t + 1e-6 >= next_t:
                yield t, i, frame
                next_t += step
                # 원본 fps가 target보다 낮을 때 next_t가 밀리지 않게
                if next_t < t:
                    next_t = t + step
            i += 1
        self.cap.release()


def brightness(frame):
    """작게 줄인 흑백 평균 밝기 (0~255)"""
    small = cv2.resize(frame, (160, 90), interpolation=cv2.INTER_AREA)
    return float(cv2.cvtColor(small, cv2.COLOR_BGR2GRAY).mean())


class LightMeter:
    """bin_sec 간격으로 평균 밝기를 모은다 → light.csv 행"""

    def __init__(self, bin_sec=1.0):
        self.bin = float(bin_sec)
        self.acc = {}

    def add(self, t_sec, frame):
        k = int(t_sec // self.bin)
        s, n = self.acc.get(k, (0.0, 0))
        self.acc[k] = (s + brightness(frame), n + 1)

    def rows(self, video_name):
        return [{"video": video_name, "sec": round(k * self.bin, 3), "brightness": round(s / n, 2)}
                for k, (s, n) in sorted(self.acc.items())]


if __name__ == "__main__":
    import sys
    r = VideoReader(sys.argv[1], 15)
    lm = LightMeter(1)
    n = 0
    for t, i, f in r.frames():
        lm.add(t, f)
        n += 1
    print(f"{sys.argv[1]}: 원본 {r.src_fps:.2f}fps {r.n_src}프레임 {r.width}x{r.height} → 15fps {n}프레임")
    print(np.round([row["brightness"] for row in lm.rows("x")][:10], 1))
