"""AI-6 3~4단계: 48프레임 구간 만들기·정규화 → 통합 4클래스 GRU 분류 → windows.csv 행

전처리는 학습 데이터와 같은 함수를 그대로 쓴다 (prepare_door_dataset.interpolate·make_windows).
  - 정규화: 구간의 골반 중앙 평균을 원점으로, 목–골반 길이 중앙값으로 나눔
  - 신뢰도 채널: 1 관측, 0.5 보간, 0 결측 (결측 좌표는 0)
학습과 다른 점: 실시간에는 미래 프레임이 없으므로 보간을 영상 전체가 아니라 구간(48프레임) 안에서만 한다.

구간은 인과적으로 만든다: 프레임 e까지 쌓였을 때 [e-48, e) 구간을 stride(8)마다 판정.
골반·목이 구간 전체에서 한 번도 안 보이면(사람 없음) 그 구간은 판정하지 않는다.
"""
import os
import sys
from collections import Counter

import numpy as np
import torch

_ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, os.path.join(_ROOT, "ai", "baseline"))
from prepare_door_dataset import interpolate, make_windows  # noqa: E402
from train_baseline import GRUClassifier, predict  # noqa: E402

CLASS_KEYS = ["p_normal", "p_symptom", "p_intrusion", "p_climb"]  # 통합 4클래스 순서 (train_climb.py unified)


def build_windows(kp, win, stride, max_gap):
    """kp: (T,16,2) 픽셀 좌표 NaN=결측 → [(시작 인덱스, x (win,16,3))]"""
    out = []
    zeros = np.zeros(win, dtype=np.int64)
    blank = np.array([""] * win, dtype=object)
    for e in range(win, len(kp) + 1, stride):
        s = e - win
        seg_i, conf = interpolate(kp[s:e], max_gap)
        res = make_windows(seg_i, conf, zeros, blank, win, win, 0.0)  # 라벨 없이 정규화만 (purity 0)
        if res:
            out.append((s, res[0][1]))
    return out


class Classifier:
    def __init__(self, mcfg, device):
        self.device = "cuda" if (device != "cpu" and torch.cuda.is_available()) else "cpu"
        self.version = mcfg["version"]
        state = torch.load(mcfg["checkpoint"], map_location=self.device)
        # 최종 모델(train_climb_final.py): {"model": state_dict, "config": {...}} / Fold 임시 모델: state_dict만
        ck_cfg = {}
        if isinstance(state, dict) and "model" in state:
            ck_cfg, state = state.get("config", {}), state["model"]
        self.n_cls = ck_cfg.get("n_cls", mcfg.get("n_cls", 4))
        hidden = ck_cfg.get("hidden", mcfg.get("hidden", 128))
        for key, want in (("n_cls", mcfg.get("n_cls")), ("hidden", mcfg.get("hidden"))):
            if want is not None and key in ck_cfg and ck_cfg[key] != want:
                print(f"[주의] settings.yaml model.{key}={want}와 체크포인트 {key}={ck_cfg[key]}가 다름 → 체크포인트 값 사용")
        self.ck_config = ck_cfg
        self.model = GRUClassifier(n_joints=ck_cfg.get("n_joints", 16), n_ch=ck_cfg.get("n_ch", 3), hidden=hidden,
                                   n_cls=self.n_cls).to(self.device)
        self.model.load_state_dict(state)
        self.model.eval()

    def __call__(self, X):
        if len(X) == 0:
            return np.zeros((0, self.n_cls), dtype=np.float32)
        return predict(self.model, X, self.device)


def window_rows(video, poses, wins, probs, version):
    """windows.csv 행. 시각은 영상 시작부터 초 (라벨링 도구와 같은 '원본 프레임 번호 ÷ fps' 기준)"""
    t, fr, zone = poses["t"], poses["frame"], poses["zone"]
    rows = []
    for (s, _x), p in zip(wins, probs):
        e = s + len(_x) - 1
        zs = [z for z in zone[s:e + 1] if z]
        row = {"video": video, "track_id": 1, "start_sec": round(float(t[s]), 3), "end_sec": round(float(t[e]), 3),
               "start_frame": int(fr[s]), "zone_id": Counter(zs).most_common(1)[0][0] if zs else "",
               "model_version": version}
        row.update({k: round(float(v), 4) for k, v in zip(CLASS_KEYS, p)})
        rows.append(row)
    return rows


WINDOW_FIELDS = ["video", "track_id", "start_sec", "end_sec", "start_frame", "zone_id"] + CLASS_KEYS + ["model_version"]
