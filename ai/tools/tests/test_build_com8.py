import csv
import os
import sys
import tempfile
import unittest

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, ".."))
import build_com8 as B  # noqa: E402


def fake_pose(path, n=300, door=(900.0, 400.0), step=2):
    """15fps 프레임 n개, 원본 프레임 번호는 0,2,4,… (30fps → 15fps). 사람은 화면 가운데에서 조금씩 움직임"""
    rng = np.random.default_rng(0)
    kp = np.zeros((n, 16, 2), dtype=np.float32)
    base = np.array([[960, 300 + 25 * j] for j in range(15)], dtype=np.float32)
    for t in range(n):
        kp[t, :15] = base + rng.normal(0, 3, (15, 2))
    kp[:, 15] = door if door is not None else np.nan
    np.savez_compressed(path, t=np.arange(n) / 15, frame=np.arange(n) * step, kp=kp,
                        box=np.zeros((n, 4), np.float32), zone=np.array([""] * n))


def write_labels(path, rows):
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["video", "action", "start_frame", "end_frame", "start_sec", "end_sec", "labeler", "note"])
        w.writerows(rows)


class T(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.poses = os.path.join(self.d, "poses")
        os.makedirs(self.poses)
        fake_pose(os.path.join(self.poses, "COM8_H1_I1-A17_lit_01.npz"))
        fake_pose(os.path.join(self.poses, "COM8_H1_N1_lit_01.npz"))
        fake_pose(os.path.join(self.poses, "COM8_H3_N1_sensor_01.npz"))
        fake_pose(os.path.join(self.poses, "COM8_H4_I1-A17_lit_01.npz"))
        self.labels = os.path.join(self.d, "labels_train.csv")
        write_labels(self.labels, [
            ["COM8_H1_I1-A17_lit_01.mp4", "intrusion_attempt", 100, 500, "", "", "a", ""],
            ["COM8_H1_N1_lit_01.mp4", "normal", 0, 590, "", "", "a", ""],
            ["COM8_H3_N1_sensor_01.mp4", "normal", 0, 590, "", "", "a", ""],
            ["COM8_H4_I1-A17_lit_01.mp4", "intrusion_attempt", 0, 590, "", "", "a", ""],
        ])
        self.excl = os.path.join(self.d, "excl.csv")
        with open(self.excl, "w", encoding="utf-8") as f:
            f.write("video,reason\nCOM8_H4_I1-A17_lit_01.mp4,연기 불일치\n")

    def args(self, **kw):
        a = dict(poses=self.poses, labels=self.labels, exclude=self.excl, out=os.path.join(self.d, "out"),
                 holdout="", merge_door="", win=48, stride=16, purity=0.8, max_gap=8, max_per_clip=0,
                 allow_no_door=False)
        a.update(kw)
        return type("A", (), a)

    def test_frame_labels_maps_original_frames(self):
        frames = np.arange(10) * 2  # 0,2,…,18
        lab = B.frame_labels(frames, [(4, 9, 2)])
        self.assertEqual(lab.tolist(), [-1, -1, 2, 2, 2, -1, -1, -1, -1, -1])

    def test_frame_labels_conflict_is_unlabeled(self):
        lab = B.frame_labels(np.arange(6), [(0, 3, 0), (2, 5, 2)])
        self.assertEqual(lab.tolist(), [0, 0, -1, -1, 2, 2])

    def test_build_labels_exclude_and_keys(self):
        m = B.build(self.args())
        d = np.load(os.path.join(self.d, "out", "com8_train.npz"))
        self.assertEqual(set(d.files), set(B.KEYS))
        self.assertEqual(d["X"].shape[1:], (48, 16, 3))
        self.assertNotIn("COM8_H4_I1-A17_lit_01", set(d["clip"]))
        self.assertEqual(m["excluded"], ["COM8_H4_I1-A17_lit_01"])
        # 침입 구간은 원본 100~500 → 포즈 50~250, 정상 클립은 전부
        self.assertEqual(set(d["y"][d["clip"] == "COM8_H1_I1-A17_lit_01"].tolist()), {2})
        self.assertEqual(set(d["y"][d["clip"] == "COM8_H1_N1_lit_01"].tolist()), {0})
        self.assertEqual(set(d["place"].tolist()), {"H1", "H3"})
        self.assertTrue(all(g.startswith("COM8-") for g in d["group"]))
        # y_fine 은 문 앞 데이터와 같은 정수 인덱스 (N=0, A17=5)
        self.assertEqual(d["y_fine"].dtype.kind, "i")
        self.assertEqual(set(d["y_fine"][d["clip"] == "COM8_H1_I1-A17_lit_01"].tolist()), {5})
        self.assertEqual(set(d["y_fine"][d["clip"] == "COM8_H1_N1_lit_01"].tolist()), {0})
        # 도어락 점은 0 이 아닌 값으로 들어감 (정규화 좌표, conf 1)
        self.assertTrue((d["X"][:, :, 15, 2] == 1).all())

    def test_cap_and_holdout(self):
        B.build(self.args(max_per_clip=3, holdout="H3"))
        tr = np.load(os.path.join(self.d, "out", "com8_train.npz"))
        te = np.load(os.path.join(self.d, "out", "com8_test.npz"))
        self.assertTrue(all(c <= 3 for c in np.unique(tr["clip"], return_counts=True)[1]))
        self.assertEqual(set(te["place"].tolist()), {"H3"})
        self.assertNotIn("H3", set(tr["place"].tolist()))

    def test_missing_door_stops(self):
        fake_pose(os.path.join(self.poses, "COM8_H1_N1_lit_01.npz"), door=None)
        with self.assertRaises(SystemExit):
            B.build(self.args())

    def test_merge_door_keeps_long_names(self):
        door = os.path.join(self.d, "door")
        os.makedirs(door)
        base = {"X": np.zeros((2, 48, 16, 3), np.float16), "y": np.array([0, 2]), "y_fine": np.array([0, 5]),
                "clip": np.array(["c1", "c2"]), "group": np.array(["g", "g"]), "day_night": np.array(["d", "d"]),
                "place": np.array(["p", "p"]), "start": np.array([0, 0])}
        for s in ("train", "val", "test"):
            np.savez_compressed(os.path.join(door, f"{s}.npz"), **base)
        m = B.build(self.args(merge_door=door))
        out = os.path.join(self.d, "out", "door_plus_com8")
        tr = np.load(os.path.join(out, "train.npz"))
        self.assertGreater(len(tr["y"]), 2)
        self.assertIn("COM8_H1_N1_lit_01", set(tr["clip"].tolist()))
        self.assertTrue(os.path.exists(os.path.join(out, "val.npz")))
        self.assertEqual(m["merged_into"]["train_windows"], len(tr["y"]))
        self.assertEqual(tr["y_fine"].dtype.kind, "i")

    def test_mixed_clip_labels_each_window(self):
        """한 침입 클립에 normal + intrusion 구간: y_fine 과 meta 통계가 구간마다 따로"""
        write_labels(self.labels, [
            ["COM8_H1_I1-A17_lit_01.mp4", "normal", 0, 200, "", "", "a", ""],
            ["COM8_H1_I1-A17_lit_01.mp4", "intrusion_attempt", 250, 590, "", "", "a", ""],
        ])
        m = B.build(self.args())
        d = np.load(os.path.join(self.d, "out", "com8_train.npz"))
        y, f = d["y"].tolist(), d["y_fine"].tolist()
        self.assertEqual(set(y), {0, 2})
        self.assertTrue(all((fi == 0) if yi == 0 else (fi == 5) for yi, fi in zip(y, f)))
        self.assertEqual(m["clips"], {"H1:침입 시도": 1})
        self.assertEqual(m["windows"]["H1:정상"], y.count(0))
        self.assertEqual(m["windows"]["H1:침입 시도"], y.count(2))

    def test_holdout_is_case_insensitive_and_checked(self):
        B.build(self.args(holdout="h3"))
        te = np.load(os.path.join(self.d, "out", "com8_test.npz"))
        self.assertEqual(set(te["place"].tolist()), {"H3"})
        with self.assertRaises(SystemExit):
            B.build(self.args(holdout="H9"))


if __name__ == "__main__":
    unittest.main()
