"""AI-16 주의(CAUTION·LOITERING) → SUSPECT 상향 테스트 (GPU·모델 없이)

    python -m unittest inference/tests/test_alarm_caution.py -v      (레포 루트에서)
"""
import os
import shutil
import sys
import tempfile
import unittest

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
INF = os.path.join(HERE, "..")
sys.path.insert(0, INF)
sys.path.insert(0, os.path.join(INF, "tools"))
sys.path.insert(0, HERE)
import alarm  # noqa: E402
import mock_backend  # noqa: E402
from backend_client import BackendClient, Request, Sender  # noqa: E402
from test_worker import CAM, CONFIG, KEY, ZONE, free_port, synth_rows, write_windows  # noqa: E402
import worker  # noqa: E402

FPS = 15.0
BASE = {"th": 0.7, "k": 5, "merge_gap_sec": 30, "max_event_sec": 180, "gap_tol_sec": 0.8}
CAUTION = {**BASE, "caution_sec": 20, "caution_bridge_sec": 2.0}


def frames(duration, door_fn, zone=ZONE):
    """15fps 프레임 (t, 영역, 문 앞). door_fn(t)가 참이면 문 앞"""
    return [(round(i / FPS, 3), zone, bool(door_fn(i / FPS))) for i in range(int(duration * FPS))]


def run(cfg, frame_list, rows=()):
    """프레임과 구간을 시간순으로 섞어 넣는다 (구간은 끝 시각에 도착)"""
    t = alarm.AlarmTracker(cfg, "v.mp4", CAM, "m")
    items = [(f[0], 0, f) for f in frame_list] + [(r["end_sec"], 1, r) for r in rows]
    acts = []
    for _, kind, x in sorted(items, key=lambda i: (i[0], i[1])):
        if kind == 0:
            acts += t.feed_presence(*x)
        else:
            acts += t.tick(x["start_sec"]) + t.feed(x)
    return acts + t.flush()


def float_rows(rows):
    return [{**r, **{k: float(r[k]) for k in ("start_sec", "end_sec", "p_intrusion", "p_climb")}} for r in rows]


class CautionTest(unittest.TestCase):
    def test_off_by_default(self):
        acts = run(BASE, frames(60, lambda t: True))
        self.assertEqual(acts, [])

    def test_opens_after_caution_sec_with_short_gaps(self):
        # 2초부터 문 앞, 10초에 1.5초 끊김(이어짐) → 22초에 열림, started = 2초
        acts = run(CAUTION, frames(50, lambda t: t >= 2 and not (10 <= t < 11.5) and t < 35))
        self.assertEqual([k for k, _ in acts], ["open", "close"])
        op, cl = acts[0][1], acts[1][1]
        self.assertEqual((op["level"], op["action"]), ("CAUTION", "LOITERING"))
        self.assertAlmostEqual(op["start_sec"], 2.0, delta=0.1)
        self.assertAlmostEqual(op["alert_sec"], 22.0, delta=0.1)
        self.assertAlmostEqual(cl["end_sec"], 35.0, delta=0.1)  # 마지막 문 앞 시각

    def test_long_gap_restarts_count(self):
        # 3초 끊김 → 체류를 다시 센다: 2~12초(10초) + 15~30초(15초) → 20초를 못 채움
        acts = run(CAUTION, frames(60, lambda t: 2 <= t < 12 or 15 <= t < 30))
        self.assertEqual(acts, [])

    def test_upgrade_keeps_event_id(self):
        # 0초부터 문 앞, 25~40초 침입 확률 높음 → 20초 CAUTION, 약 28초 SUSPECT로 상향, 새 이벤트 없음
        rows = float_rows(synth_rows("v.mp4", 70, [(25, 40)]))
        acts = run(CAUTION, frames(45, lambda t: True), rows)
        self.assertEqual([k for k, _ in acts], ["open", "upgrade", "close"])
        (_, op), (_, up), (_, cl) = acts
        self.assertEqual(op["event_id"], up["event_id"])
        self.assertEqual(up["event_id"], cl["event_id"])
        self.assertEqual((op["level"], op["action"]), ("CAUTION", "LOITERING"))
        self.assertEqual((up["level"], up["action"]), ("SUSPECT", "INTRUSION_ATTEMPT"))
        self.assertEqual(up["start_sec"], op["start_sec"])  # started_at은 그대로
        self.assertGreater(up["max_prob"], 0.9)
        self.assertEqual(cl["level"], "SUSPECT")

    def test_suspect_first_blocks_caution(self):
        rows = float_rows(synth_rows("v.mp4", 70, [(3, 15)]))
        acts = run(CAUTION, frames(40, lambda t: True), rows)
        self.assertEqual([(k, e["level"]) for k, e in acts], [("open", "SUSPECT"), ("close", "SUSPECT")])

    def test_upgrade_with_dwell_rule(self):
        cfg = {**CAUTION, "th": 0.5, "dwell_sec": 14, "dwell_frac": 0.4}
        rows = float_rows(synth_rows("v.mp4", 80, [(18, 60)]))
        acts = run(cfg, frames(70, lambda t: True), rows)
        self.assertEqual([k for k, _ in acts], ["open", "upgrade", "close"])

    def test_batch_detect_events_unchanged(self):
        rows = float_rows(synth_rows("v.mp4", 120, [(10, 20), (70, 80)]))
        self.assertEqual([(e["start_sec"], e["end_sec"]) for e in alarm.detect_events(rows, CAUTION, "v", CAM, "m")],
                         [(e["start_sec"], e["end_sec"]) for e in alarm.detect_events(rows, BASE, "v", CAM, "m")])


class DoorZoneTest(unittest.TestCase):
    def test_same_as_rescore_rule(self):
        dz = worker.DoorZone(3.0, 15)
        kp = np.full((16, 2), np.nan)
        kp[1], kp[8], kp[15] = (500, 300), (500, 400), (520, 350)  # 몸통 100px, 도어락
        self.assertTrue(dz(kp, (450, 200, 550, 600)))     # 발 (500,600): 도어락에서 251px = 2.5 몸통
        self.assertFalse(dz(kp, (450, 200, 550, 700)))    # 발 (500,700): 3.5 몸통
        self.assertFalse(dz(kp, None))                    # 사람 없음


class BackendUpgradeTest(unittest.TestCase):
    def setUp(self):
        self.port = free_port()
        self.httpd, self.state = mock_backend.serve(self.port, KEY, {CAM: CONFIG})
        self.tmp = tempfile.mkdtemp()
        self.base = f"http://127.0.0.1:{self.port}"
        self.client = BackendClient(self.base, KEY)

    def tearDown(self):
        self.httpd.shutdown()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def post(self, eid, level="CAUTION", action="LOITERING"):
        return self.client.call(Request("POST", "/api/events", json_body={
            "event_id": eid, "camera_id": CAM, "zone_id": ZONE, "level": level, "action": action,
            "started_at": "2026-12-07T10:00:00+09:00", "confidence": 0.3, "model_version": "m"}))[0]

    def patch(self, eid, body):
        return self.client.call(Request("PATCH", f"/api/events/{eid}", json_body=body))[0]

    def test_contract_3_2_rules(self):
        a = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a11"
        self.assertEqual(self.post(a), 201)
        self.assertEqual(self.state.notifications, [])                                   # CAUTION POST는 알림 없음
        self.assertEqual(self.patch(a, {"level": "SUSPECT"}), 400)                       # action 빠짐
        self.assertEqual(self.patch(a, {"level": "SUSPECT", "action": "LOITERING"}), 400)
        self.assertEqual(self.patch(a, {"action": "INTRUSION_ATTEMPT"}), 400)            # action만
        self.assertEqual(self.patch(a, {"level": "CAUTION", "action": "LOITERING"}), 400)
        self.assertEqual(self.patch(a, {"level": "SUSPECT", "action": "INTRUSION_ATTEMPT"}), 200)
        self.assertEqual(self.state.notifications, [a])                                  # 상향 알림
        self.assertEqual(self.patch(a, {"level": "SUSPECT", "action": "INTRUSION_ATTEMPT"}), 200)  # 재시도
        self.assertEqual(self.patch(a, {"level": "SUSPECT", "action": "DOOR_TAMPERING"}), 400)     # 다른 action
        self.assertEqual(self.patch(a, {"ended_at": "2026-12-07T10:01:00+09:00"}), 200)
        self.assertEqual(self.patch(a, {"level": "SUSPECT", "action": "INTRUSION_ATTEMPT"}), 409)  # 종료 뒤

    def test_replay_with_frames_end_to_end(self):
        rows = synth_rows("demo.mp4", 70, [(25, 40)])
        wpath = os.path.join(self.tmp, "windows.csv")
        write_windows(wpath, rows)
        fpath = os.path.join(self.tmp, "features_frames.csv")
        with open(fpath, "w", encoding="utf-8") as f:
            f.write("video,t,present,in_zone,door_zone\n")
            for t, _, d in frames(45, lambda t: True):
                f.write(f"demo.mp4,{t},1,1,{int(d)}\n")
        settings = os.path.join(self.tmp, "settings.yaml")
        import yaml
        with open(os.path.join(INF, "settings.yaml"), encoding="utf-8") as f:
            s = yaml.safe_load(f)
        s["alarm"]["caution_sec"] = 20
        with open(settings, "w", encoding="utf-8") as f:
            yaml.safe_dump(s, f, allow_unicode=True)
        os.environ["WORKER_API_KEY"] = KEY
        sink = worker.main(["--backend", self.base, "--camera-id", CAM, "--fast", "--no-heartbeat",
                            "--settings", settings, "--replay-windows", wpath, "--replay-video", "demo.mp4",
                            "--replay-frames", fpath, "--out", os.path.join(self.tmp, "out"),
                            "--outbox", os.path.join(self.tmp, "outbox"),
                            "--start-at", "2026-12-07T10:00:00+09:00"])
        self.assertEqual((sink.n_open, sink.n_upgrade, sink.n_close), (1, 1, 1))
        (ev,) = self.state.events.values()
        self.assertEqual((ev["level"], ev["action"], ev["status"]), ("SUSPECT", "INTRUSION_ATTEMPT", "ENDED"))
        self.assertEqual(ev["started_at"], "2026-12-07T10:00:00+09:00")
        self.assertEqual(ev["patches"][0]["level"], "SUSPECT")
        self.assertEqual(ev["patches"][0]["action"], "INTRUSION_ATTEMPT")
        self.assertEqual(self.state.notifications, [ev["event_id"]])
        self.assertTrue(all(st < 400 for _, _, st, _ in self.state.log))

    def test_replay_zone_frames_caution_upgrade(self):
        """녹화 흐름(#105): windows.csv 영역(com5-P1-door) → 카메라 영역으로 바꾼 뒤 프레임 체류 → CAUTION → 상향"""
        rows = synth_rows("demo.mp4", 70, [(25, 40)], zone="com5-P1-door")
        wpath = os.path.join(self.tmp, "windows.csv")
        write_windows(wpath, rows)
        fpath = os.path.join(self.tmp, "features_frames.csv")
        with open(fpath, "w", encoding="utf-8") as f:
            f.write("video,t,present,in_zone,door_zone\n")
            for t, _, d in frames(45, lambda t: True):
                f.write(f"demo.mp4,{t},1,1,{int(d)}\n")
        settings = os.path.join(self.tmp, "settings.yaml")
        import yaml
        with open(os.path.join(INF, "settings.yaml"), encoding="utf-8") as f:
            s = yaml.safe_load(f)
        s["alarm"]["caution_sec"] = 10
        with open(settings, "w", encoding="utf-8") as f:
            yaml.safe_dump(s, f, allow_unicode=True)
        os.environ["WORKER_API_KEY"] = KEY
        sink = worker.main(["--backend", self.base, "--camera-id", CAM, "--fast", "--no-heartbeat",
                            "--settings", settings, "--replay-windows", wpath, "--replay-video", "demo.mp4",
                            "--replay-frames", fpath, "--out", os.path.join(self.tmp, "out"),
                            "--outbox", os.path.join(self.tmp, "outbox"),
                            "--start-at", "2026-12-07T10:00:00+09:00"])
        self.assertEqual((sink.n_open, sink.n_upgrade, sink.n_close), (1, 1, 1))
        (ev,) = self.state.events.values()
        self.assertEqual(ev["zone_id"], ZONE)
        self.assertEqual((ev["level"], ev["action"], ev["status"]), ("SUSPECT", "INTRUSION_ATTEMPT", "ENDED"))
        self.assertEqual(ev["patches"][0]["level"], "SUSPECT")
        self.assertEqual(self.state.notifications, [ev["event_id"]])
        self.assertTrue(all(st < 400 for _, _, st, _ in self.state.log))


if __name__ == "__main__":
    unittest.main()
