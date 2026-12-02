"""rescore_poses 손·도어락 특징 테스트 (GPU·모델·torch 없이). 값을 미리 정한 가짜 poses로 확인한다.

    python -m unittest inference/tests/test_rescore_poses.py -v      (레포 루트에서)

#89 리뷰 1번(손목이 안 보이는 동안 근접이 이어져 near_sec이 부풀던 문제)을 다시 잡기 위한 테스트를 포함한다.
"""
import csv
import json
import os
import subprocess
import sys
import tempfile
import types
import unittest

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
INF = os.path.join(HERE, "..")
sys.path.insert(0, INF)
import rescore_poses as R  # noqa: E402

FPS = 15
DOOR = np.array([900.0, 420.0], np.float32)
TORSO = 100.0  # 목(y=400)–골반(y=500)


def args(**kw):
    a = dict(hand_r=0.5, hand_exit=1.5, hand_reset_sec=2.0, torso_sec=1.0, dwell_gap=1.0, door_k=3.0)
    a.update(kw)
    return types.SimpleNamespace(**a)


class Clip:
    """사람 한 명. 손목은 기본 도어락에서 2.0 몸통 거리, 발은 도어락에서 멀리(10 몸통). 구간별로 바꿔 쓴다"""

    def __init__(self, sec):
        self.T = int(sec * FPS)
        self.t = np.arange(self.T) / FPS
        self.kp = np.full((self.T, 16, 2), np.nan, np.float32)
        self.kp[:, :15] = [600, 450]                 # 나머지 관절(값은 안 씀)
        self.kp[:, 1] = [600, 400]                   # 목
        self.kp[:, 8] = [600, 500]                   # 골반
        self.kp[:, 4] = DOOR - [200, 0]              # 오른손목: 2.0 몸통
        self.kp[:, 7] = np.nan                       # 왼손목은 안 보임 (오른손목만으로 확인)
        self.kp[:, 15] = DOOR
        self.box = np.tile(np.array([560, 300, 640, 1420], np.float32), (self.T, 1))  # 발 (600, 1420): 10 몸통

    def sel(self, a, b):
        return (self.t >= a - 1e-9) & (self.t < b - 1e-9)

    def hand(self, a, b, dist):
        self.kp[self.sel(a, b), 4] = DOOR - [dist * TORSO, 0]

    def hide_wrist(self, a, b):
        self.kp[self.sel(a, b), 4] = np.nan

    def leave(self, a, b):
        m = self.sel(a, b)
        self.kp[m, :15] = np.nan
        self.box[m] = np.nan

    def feet_at_door(self, a, b, dist):
        m = self.sel(a, b)
        self.box[m, 3] = DOOR[1] + dist * TORSO
        self.box[m, 0], self.box[m, 2] = DOOR[0] - 40, DOOR[0] + 40

    def run(self, zone=None, **kw):
        zone = np.array(["z"] * self.T if zone is None else zone)
        f = R.features(self.kp, self.box, self.t, zone, args(**kw))
        return f, R.summarize(self.t, f, kw.get("dwell_gap", 1.0))


class NearTest(unittest.TestCase):
    def test_review_case_wrist_hidden_after_near(self):
        """리뷰 재현: 근접 2초 뒤 손목이 20초 안 보이면 near_sec은 2초 (예전 코드는 22초)"""
        c = Clip(23)
        c.hand(0, 2, 0.2)
        c.hide_wrist(2, 22)
        _, s = c.run()
        self.assertAlmostEqual(s["near_sec"], 2.0, places=1)
        self.assertEqual(s["near_count"], 1)

    def test_short_occlusion_is_same_approach(self):
        """근접 중 손목이 0.5초 가려졌다 다시 보이면 같은 접근 (횟수 1), 가려진 시간은 근접 시간에서 뺌"""
        c = Clip(6)
        c.hand(1, 5, 0.2)
        c.hide_wrist(2, 2.5)
        f, s = c.run()
        self.assertEqual(s["near_count"], 1)
        self.assertAlmostEqual(s["near_sec"], 3.5, places=1)
        self.assertTrue((f["near"][c.sel(2, 2.5)] == -1).all())

    def test_long_wrist_missing_resets(self):
        """손목 결측이 2초를 넘으면 초기화 → 다시 손을 대면 새 접근 (횟수 2)"""
        c = Clip(8)
        c.hand(0, 2, 0.2)
        c.hide_wrist(2, 4.6)   # 2.6초
        c.hand(4.6, 6, 0.2)
        _, s = c.run()
        self.assertEqual(s["near_count"], 2)

    def test_wrist_missing_under_reset_keeps_state(self):
        """손목 결측 1.5초(2초 이하)는 같은 접근"""
        c = Clip(8)
        c.hand(0, 2, 0.2)
        c.hide_wrist(2, 3.5)
        c.hand(3.5, 6, 0.2)
        _, s = c.run()
        self.assertEqual(s["near_count"], 1)

    def test_track_lost_resets(self):
        """사람이 1초 넘게 안 보이면(추적 끊김) 2초가 안 돼도 초기화 → 새 접근"""
        c = Clip(8)
        c.hand(0, 2, 0.2)
        c.leave(2, 3.5)        # 1.5초
        c.hand(3.5, 6, 0.2)
        _, s = c.run()
        self.assertEqual(s["near_count"], 2)

    def test_hysteresis(self):
        """r과 1.5r 사이를 오가면 같은 접근, 1.5r 밖으로 나간 게 보이면 다음은 새 접근"""
        c = Clip(10)
        c.hand(1, 2, 0.3)
        c.hand(2, 3, 0.6)      # 0.5 < 0.6 < 0.75 → 유지
        c.hand(3, 4, 0.3)
        c.hand(4, 5, 1.0)      # 0.75 밖 → 나감
        c.hand(5, 6, 0.3)
        _, s = c.run()
        self.assertEqual(s["near_count"], 2)
        self.assertAlmostEqual(s["near_sec"], 4.0, places=1)


class DwellTest(unittest.TestCase):
    def test_door_dwell_vs_zone(self):
        """감시영역이 화면 전체면 zone_sec = 보인 시간. door_sec은 발이 도어락 k 몸통 안인 시간만"""
        c = Clip(30)
        c.leave(0, 5)
        c.feet_at_door(10, 18, 2.0)     # 8초 동안 문 앞 (2.0 < 3.0)
        zone = np.where(R.present_mask(c.kp), "z", "")
        _, s = c.run(zone=zone)
        self.assertAlmostEqual(s["zone_sec"], 25.0, places=1)
        self.assertAlmostEqual(s["door_sec"], 8.0, places=1)
        self.assertAlmostEqual(s["door_max_sec"], 8.0, places=1)

    def test_door_k(self):
        c = Clip(10)
        c.feet_at_door(0, 10, 2.0)
        self.assertAlmostEqual(c.run(door_k=3.0)[1]["door_sec"], 10.0, places=1)
        self.assertAlmostEqual(c.run(door_k=1.5)[1]["door_sec"], 0.0, places=1)


class DoorTest(unittest.TestCase):
    def test_replace_keep_vs_all(self):
        kp = np.zeros((10, 16, 2), np.float32)
        kp[:3, 15] = np.nan
        k2, n = R.replace_door(kp, (1.0, 2.0), "keep")
        self.assertEqual(n, 7)
        self.assertTrue(np.isnan(k2[:3, 15]).all() and (k2[3:, 15] == [1, 2]).all())
        k3, n = R.replace_door(kp, (1.0, 2.0), "all")
        self.assertEqual(n, 10)
        self.assertTrue((kp[:3, 15] != kp[:3, 15]).all())  # 원본은 안 바뀜


class CliTest(unittest.TestCase):
    def test_no_model_run(self):
        """--no-model로 특징 파일이 만들어지고, door_points 좌표가 들어감 (확장자 다른 이름도 맞춤)"""
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(f"{d}/poses")
            c = Clip(10)
            c.hand(2, 5, 0.2)
            zone = np.where(R.present_mask(c.kp), "z", "")
            np.savez_compressed(f"{d}/poses/COM5_P3_N1_lit_01.npz", t=c.t, frame=np.arange(c.T) * 2, kp=c.kp,
                                box=c.box, zone=zone)
            json.dump({"videos": [{"video": "COM5_P3_N1_lit_01.MOV", "camera_id": "c", "size": [1920, 1080]}]},
                      open(f"{d}/run.json", "w"))
            # 좌표를 원래와 같게(900/1920, 420/1080) → 특징이 위 테스트와 같아야 함
            open(f"{d}/door.csv", "w").write(f"video,door_x,door_y,note\nCOM5_P3_N1_lit_01,{900/1920},{420/1080},moving\n")
            subprocess.run([sys.executable, os.path.join(INF, "rescore_poses.py"), "--poses", f"{d}/poses",
                            "--run-json", f"{d}/run.json", "--door-points", f"{d}/door.csv", "--no-model",
                            "--out", f"{d}/out"], check=True, capture_output=True)
            v = list(csv.DictReader(open(f"{d}/out/features_videos.csv", encoding="utf-8")))[0]
            self.assertEqual((v["door_source"], v["note"]), ("door_points", "moving"))
            self.assertAlmostEqual(float(v["near_sec"]), 3.0, places=1)
            self.assertEqual(int(v["near_count"]), 1)
            rows = list(csv.DictReader(open(f"{d}/out/features_frames.csv", encoding="utf-8")))
            self.assertEqual(list(rows[0].keys()), R.FRAME_FIELDS)


if __name__ == "__main__":
    unittest.main()
