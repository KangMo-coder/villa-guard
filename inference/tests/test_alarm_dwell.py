"""체류 규칙(alarm dwell_sec) 테스트

    python -m unittest inference/tests/test_alarm_dwell.py -v      (레포 루트에서)
"""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import alarm  # noqa: E402

WIN, STRIDE, FPS = 48, 8, 15.0
BASE = {"th": 0.7, "k": 5, "merge_gap_sec": 30, "max_event_sec": 180, "gap_tol_sec": 0.8}


def rows(duration, hit_fn, zone="z1"):
    """15fps·48프레임·8간격 구간. hit_fn(구간 시작초, 순번) 이 참이면 침입 확률 0.95"""
    out, s, i = [], 0, 0
    while (s + WIN) / FPS <= duration:
        t0, t1 = s / FPS, (s + WIN - 1) / FPS
        p = 0.95 if hit_fn(t0, i) else 0.05
        out.append({"video": "v.mp4", "track_id": 1, "start_sec": round(t0, 3), "end_sec": round(t1, 3),
                    "start_frame": s * 2, "zone_id": zone, "p_normal": 1 - p, "p_symptom": 0.0,
                    "p_intrusion": p, "p_climb": 0.0})
        s += STRIDE
        i += 1
    return out


def events(rs, **cfg):
    return alarm.detect_events(rs, {**BASE, **cfg}, "v.mp4", "cam", "m")


class DwellTest(unittest.TestCase):
    def test_off_by_default_matches_k_rule(self):
        rs = rows(40, lambda t, i: 5 <= t <= 12)
        self.assertEqual([(e["start_sec"], e["alert_sec"]) for e in events(rs)],
                         [(e["start_sec"], e["alert_sec"]) for e in events(rs, dwell_sec=0, dwell_frac=0.5)])
        self.assertEqual(len(events(rs)), 1)

    def test_short_stop_is_ignored_long_stay_alerts(self):
        short = rows(40, lambda t, i: 5 <= t <= 10)   # 정상 귀가처럼 몇 초만 높음
        long_ = rows(60, lambda t, i: 5 <= t <= 45)   # 침입 시도처럼 오래 높음
        self.assertEqual(events(short, dwell_sec=12, dwell_frac=0.5), [])
        ev = events(long_, dwell_sec=12, dwell_frac=0.5)
        self.assertEqual(len(ev), 1)
        # 최근 12초 중 절반 이상이 감지여야 하므로, 감지가 시작되고 6초 이상 지난 뒤에 열림 (k 규칙은 약 2.7초)
        self.assertGreaterEqual(ev[0]["alert_sec"], 5 + 0.5 * 12)
        self.assertGreater(ev[0]["alert_sec"], events(long_)[0]["alert_sec"])
        self.assertAlmostEqual(ev[0]["start_sec"], 5.0, delta=0.6)  # 그 기간 첫 감지 구간의 시작

    def test_intermittent_hits_use_fraction(self):
        # 5개 중 3개 감지(60%)가 계속: k 연속 규칙으로는 이벤트가 안 열림
        rs = rows(40, lambda t, i: i % 5 < 3)
        self.assertEqual(events(rs), [])
        self.assertEqual(len(events(rs, dwell_sec=10, dwell_frac=0.5)), 1)
        self.assertEqual(events(rs, dwell_sec=10, dwell_frac=0.8), [])

    def test_tracker_open_before_close_and_same_as_batch(self):
        rs = rows(60, lambda t, i: 5 <= t <= 45)
        cfg = {**BASE, "dwell_sec": 12, "dwell_frac": 0.5}
        t = alarm.AlarmTracker(cfg, "v.mp4", "cam", "m")
        kinds = []
        for r in rs:
            kinds += [k for k, _ in t.feed(r)]
        kinds += [k for k, _ in t.flush()]
        self.assertEqual(kinds, ["open", "close"])
        self.assertEqual(len(alarm.detect_events(rs, cfg, "v.mp4", "cam", "m")), 1)

    def test_reentry_after_gap_starts_over(self):
        """앞선 방문의 구간이 체류 기간·started_at 을 채우지 않음 (#96 나영 리뷰 A·D)"""
        cfg = dict(th=0.5, dwell_sec=14, dwell_frac=0.4)
        hit_b = lambda t, i: t >= 13.5
        b = events([r for r in rows(60, hit_b) if r["start_sec"] >= 13], **cfg)
        # A: 0~4초 누가 지나감(감지 없음) → 9초 공백 → B 와 같음
        a = events([r for r in rows(60, hit_b) if r["start_sec"] <= 4 or r["start_sec"] >= 13], **cfg)
        self.assertEqual(len(b), 1)
        self.assertEqual([(e["start_sec"], e["alert_sec"]) for e in a], [(e["start_sec"], e["alert_sec"]) for e in b])
        # D: 1.5~2.6초 잠깐 감지 → 공백 → 12.5초부터 감지. started_at 은 공백 뒤 방문
        d = events([r for r in rows(60, lambda t, i: 1.5 <= t <= 2.6 or t >= 12.5)
                    if r["start_sec"] <= 2.6 or r["start_sec"] >= 12.5], **cfg)
        self.assertEqual(len(d), 1)
        self.assertGreaterEqual(d[0]["start_sec"], 12.5)
        self.assertGreaterEqual(d[0]["alert_sec"], 12.5 + 0.9 * 14)

    def test_short_gap_keeps_the_visit(self):
        """이벤트가 열리기 전 약 1.6초 안 잡힘(구간 시작 간격 2.13초)은 같은 방문으로 이어서 본다 (#96 재리뷰)"""
        cfg = dict(th=0.5, dwell_sec=14, dwell_frac=0.4)
        full = events(rows(60, lambda t, i: t >= 5), **cfg)
        self.assertGreater(full[0]["alert_sec"], 10.5)  # 공백이 이벤트 열리기 전에 있어야 의미가 있음
        short = [r for r in rows(60, lambda t, i: t >= 5) if not (9 < r["start_sec"] < 10.5)]
        self.assertEqual([(e["start_sec"], e["alert_sec"]) for e in events(short, **cfg)],
                         [(e["start_sec"], e["alert_sec"]) for e in full])
        # 같은 자리에서 2초 넘게 안 잡히면 새 방문으로 보고 다시 지켜봄 → 경보가 늦어짐
        long_ = [r for r in rows(60, lambda t, i: t >= 5) if not (9 < r["start_sec"] < 12)]
        ev = events(long_, **cfg)
        self.assertGreaterEqual(ev[0]["start_sec"], 12)
        self.assertGreater(ev[0]["alert_sec"], full[0]["alert_sec"])

if __name__ == "__main__":
    unittest.main()
