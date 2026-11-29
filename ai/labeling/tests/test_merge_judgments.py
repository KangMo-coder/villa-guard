"""COM-8 두 명 판정 합치기 테스트

    python -m unittest ai/labeling/tests/test_merge_judgments.py -v      (레포 루트에서)
"""
import csv
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
LAB = os.path.join(HERE, "..")
sys.path.insert(0, LAB)
import merge_judgments as M  # noqa: E402

SCRIPT = os.path.join(LAB, "merge_judgments.py")


def seg(video, action, s=10, e=50):
    return {"video": video, "action": action, "start_frame": str(s), "end_frame": str(e), "start_sec": "",
            "end_sec": "", "labeler": "유나영", "note": ""}


def judge(video, j):
    return {"video": video, "judge": j, "labeler": "강원모", "note": ""}


V = {k: f"COM8_D01_{k}_lit_01.mp4" for k in ["I1-A17", "I1-A18", "N1", "N6", "N7", "N4", "N2"]}


class DecideTest(unittest.TestCase):
    def setUp(self):
        segs = [seg(V["I1-A17"], "normal", 0, 9), seg(V["I1-A17"], "intrusion_attempt"),   # 침입 (앞은 정상 구간)
                seg(V["N1"], "intrusion_attempt"),                                          # 둘 다 침입인데 장면은 정상
                seg(V["N6"], "normal"), seg(V["N7"], "normal"), seg(V["N4"], "normal")]
        judges = [judge(V["I1-A17"], "침입"), judge(V["N1"], "intrusion_attempt"), judge(V["N6"], "애매"),
                  judge(V["N7"], "intrusion"), judge(V["N4"], "정상"), judge(V["I1-A18"], "침입")]
        self.clips, self.segs, self.warn = M.merge(segs, judges)
        self.by = {c["video"]: c for c in self.clips}

    def check(self, key, final, train, reason_part):
        c = self.by[V[key]]
        self.assertEqual((c["final"], c["train"]), (final, train), c)
        self.assertIn(reason_part, c["reason"])

    def test_agree_with_scene_is_used(self):
        self.check("I1-A17", "intrusion_attempt", 1, "")
        self.check("N4", "normal", 1, "")

    def test_b_ambiguous(self):
        self.check("N6", "ambiguous", 0, "B가 애매")

    def test_disagree_is_ambiguous(self):
        self.check("N7", "ambiguous", 0, "판정 갈림")

    def test_agree_but_scene_differs(self):
        self.check("N1", "intrusion_attempt", 0, "장면과 다름")

    def test_missing_sides(self):
        self.check("I1-A18", "", 0, "A 구간 없음")
        self.assertNotIn(V["N2"], self.by)  # 어느 쪽에도 없으면 목록에 없음

    def test_parse_and_kappa(self):
        c = self.by[V["I1-A17"]]
        self.assertEqual((c["door"], c["scene"], c["lighting"], c["expected"]), ("D01", "I1-A17", "lit", "intrusion_attempt"))
        self.assertEqual(M.kappa([("normal", "normal"), ("intrusion_attempt", "intrusion_attempt")]), 1.0)
        self.assertEqual(M.kappa([("normal", "normal")] * 3), None)  # 한 종류뿐이면 계산 불가

    def test_parse_door_ids(self):
        # 실제 촬영 문 ID (나영 P5, 주연 H1, 창현 H2)도 D01과 같이 읽혀야 함
        self.assertEqual(M.parse_name("COM8_P5_I1-A18_sensor_02.mp4"), ("P5", "I1-A18", "sensor"))
        self.assertEqual(M.parse_name("raw/H2/COM8_H2_N1_lit_01.mp4"), ("H2", "N1", "lit"))
        self.assertEqual(M.parse_name("com8_h1_n6_LIT_03.MP4"), ("H1", "N6", "lit"))
        self.assertEqual(M.parse_name("COM8_5_N1_lit_01.mp4"), ("", "", ""))  # 숫자만인 문 ID는 규칙 밖
        clips, _, _ = M.merge([seg("COM8_P5_I1-A18_lit_01.mp4", "intrusion_attempt")],
                              [judge("COM8_P5_I1-A18_lit_01.mp4", "침입")])
        self.assertEqual((clips[0]["door"], clips[0]["expected"], clips[0]["train"]), ("P5", "intrusion_attempt", 1))

    def test_bad_judge_value(self):
        clips, _, warn = M.merge([seg(V["N1"], "normal")], [judge(V["N1"], "모름")])
        self.assertEqual(len(warn["bad_judge"]), 1)
        self.assertEqual(clips[0]["reason"], "B 판정 없음")


class CliTest(unittest.TestCase):
    def test_sheet_and_merge(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(f"{d}/D01")
            for k in ("I1-A17", "N1"):
                open(f"{d}/D01/{V[k]}", "w").close()
            run = lambda *a: subprocess.run([sys.executable, SCRIPT, *a], check=True, capture_output=True, text=True)
            run("sheet", "--videos", f"{d}/D01", "--labeler", "강원모", "--out", f"{d}/judge.csv")
            r = subprocess.run([sys.executable, SCRIPT, "sheet", "--videos", f"{d}/D01", "--out", f"{d}/judge.csv"],
                               capture_output=True, text=True)
            self.assertNotEqual(r.returncode, 0)  # 이미 있으면 덮어쓰지 않음
            rows = list(csv.DictReader(open(f"{d}/judge.csv", encoding="utf-8-sig")))
            self.assertEqual([x["scene"] for x in rows], ["I1-A17", "N1"])
            for x in rows:
                x["judge"] = "침입" if x["scene"].startswith("I1") else "정상"
            with open(f"{d}/judge.csv", "w", newline="", encoding="utf-8-sig") as f:
                w = csv.DictWriter(f, fieldnames=list(rows[0]))
                w.writeheader()
                w.writerows(rows)
            with open(f"{d}/seg.csv", "w", newline="", encoding="utf-8") as f:
                w = csv.DictWriter(f, fieldnames=M.LABEL_FIELDS)
                w.writeheader()
                w.writerows([seg(V["I1-A17"], "intrusion_attempt"), seg(V["N1"], "normal")])
            run("merge", "--segments", f"{d}/seg.csv", "--judgments", f"{d}/judge.csv", "--out", f"{d}/out")
            train = list(csv.DictReader(open(f"{d}/out/labels_train.csv", encoding="utf-8")))
            self.assertEqual(len(train), 2)
            self.assertEqual(train[0]["scene"], "I1-A17")
            md = open(f"{d}/out/summary.md", encoding="utf-8").read()
            self.assertIn("일치율 2/2", md)
            self.assertIn("| D01 | lit | N6 | 3 | 0 |", md)  # 계획 대비 부족분


if __name__ == "__main__":
    unittest.main()
