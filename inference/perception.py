"""AI-6 2단계: 사람 검출·추적·포즈 → 15점 관절, 감시영역 판정, 도어락 점

검출·추적·포즈는 학습 데이터를 만든 ai/tools/extract_pose.py의 PoseExtractor를 그대로 쓴다
(학습과 실시간 추론의 관절 품질·추적 규칙을 맞추기 위해). 설정값은 settings.yaml의 detector.

제약 (Must): 카메라 하나에 대상 한 명만 추적한다 (track_id = 1). 여러 명 동시 추적은 12월 개선 때.
"""
import os
import sys

import numpy as np

_ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, os.path.join(_ROOT, "ai", "tools"))
from extract_pose import PoseExtractor, coco_to_15  # noqa: E402

DOORLOCK = 15


def zone_rects_px(cam_cfg, width, height):
    """contracts 3.4 영역(0~1)을 픽셀로. 실제 영상 해상도를 곱한다(설정의 width·height보다 영상 우선)."""
    out = []
    for z in cam_cfg.get("zones", []):
        r = z["rect"]
        x1, y1 = r["x"] * width, r["y"] * height
        x2, y2 = x1 + r["width"] * width, y1 + r["height"] * height
        dl = z.get("door_lock_point")
        door = (dl["x"] * width, dl["y"] * height) if dl else None
        out.append({"zone_id": z["zone_id"], "type": z.get("type", "PRIVATE"), "box": (x1, y1, x2, y2),
                    "area": (x2 - x1) * (y2 - y1), "door": door})
    return out


def pick_zone(zones, person_box):
    """사람 박스 아래쪽 중앙(발 위치)이 들어간 영역. 여러 개면 면적이 작은 영역 (contracts 3.4)"""
    if person_box is None:
        return None
    fx, fy = (person_box[0] + person_box[2]) / 2, person_box[3]
    hits = [z for z in zones if z["box"][0] <= fx <= z["box"][2] and z["box"][1] <= fy <= z["box"][3]]
    return min(hits, key=lambda z: z["area"]) if hits else None


class Perception:
    def __init__(self, det):
        self.kp_thr = det["kp_thr"]
        self.ex = PoseExtractor(det["det_model"], det["pose_model"], det["device"], det["det_imgsz"],
                                det["pose_imgsz"], det["det_conf"], det["pad"], det["track_memory"], det["track_gate"])

    def reset(self):
        """영상이 바뀔 때 추적 상태 초기화"""
        self.ex.reset()

    def __call__(self, frame, zones):
        """frame → (kp16 (16,2) 픽셀 좌표 NaN=결측, 사람 박스 또는 None, 영역 dict 또는 None)

        도어락 점(16번째)은 사람이 들어간 영역의 door_lock_point. 영역에 도어락이 없거나 사람이 없으면 결측.
        """
        k17 = self.ex(frame)
        box = None if k17 is None else tuple(float(v) for v in self.ex.prev)
        kp = coco_to_15(k17, self.kp_thr)
        zone = pick_zone(zones, box)
        if zone is not None and zone["door"] is not None:
            kp[DOORLOCK] = zone["door"]
        return kp, box, zone

    @property
    def stats(self):
        return dict(self.ex.stats)
