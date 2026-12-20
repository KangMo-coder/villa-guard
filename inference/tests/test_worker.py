"""AI-7 워커 테스트 (GPU·모델 없이). 목업 백엔드(inference/tools/mock_backend.py)로 계약을 지키는지 본다.

    python -m unittest inference/tests/test_worker.py -v      (레포 루트에서)

클립 테스트는 ffmpeg가 있어야 한다(없으면 건너뜀).
"""
import csv
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
INF = os.path.join(HERE, "..")
sys.path.insert(0, INF)
sys.path.insert(0, os.path.join(INF, "tools"))
import alarm  # noqa: E402
import mock_backend  # noqa: E402
import worker  # noqa: E402
from backend_client import BackendClient, Request, Sender  # noqa: E402

KEY = "test-worker-key-0123456789abcdef0123"
CAM = "cam-test"
ZONE = "zone-test-door"
CONFIG = {"camera_id": CAM, "width": 640, "height": 360,
          "zones": [{"zone_id": ZONE, "type": "PRIVATE", "rect": {"x": 0, "y": 0, "width": 1, "height": 1},
                     "door_lock_point": {"x": 0.5, "y": 0.5}}],
          "updated_at": "2026-11-07T10:00:00+09:00"}
CFG = {"th": 0.7, "k": 5, "merge_gap_sec": 30, "max_event_sec": 180, "gap_tol_sec": 0.8}
WIN, STRIDE, FPS = 48, 8, 15.0


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def synth_rows(video, duration, bursts, zone=ZONE):
    """15fps·48프레임·8간격 구간을 만들고 bursts=[(시작초, 끝초)] 안의 구간만 침입 확률 0.95"""
    rows = []
    s = 0
    while (s + WIN) / FPS <= duration:
        t0, t1 = s / FPS, (s + WIN - 1) / FPS
        hit = any(a <= t0 and t1 <= b for a, b in bursts)
        p = 0.95 if hit else 0.05
        rows.append({"video": video, "track_id": "1", "start_sec": round(t0, 3), "end_sec": round(t1, 3),
                     "start_frame": str(s * 2), "zone_id": zone, "p_normal": round(1 - p - 0.01, 4),
                     "p_symptom": 0.005, "p_intrusion": p, "p_climb": 0.005, "model_version": "test-gru"})
        s += STRIDE
    return rows


def write_windows(path, rows):
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)


class AlarmTrackerTest(unittest.TestCase):
    def test_tick_keeps_batch_result_and_open_before_close(self):
        rows = synth_rows("v.mp4", 400, [(10, 20), (35, 40), (90, 100), (130, 380)])
        batch = alarm.detect_events(rows, CFG, "v.mp4", CAM, "m")
        t = alarm.AlarmTracker(CFG, "v.mp4", CAM, "m")
        acts = []
        for r in rows:
            acts += t.tick(r["start_sec"]) + t.feed(r)
        acts += t.flush()
        closes = [e for k, e in acts if k == "close"]
        strip = lambda evs: [{k: v for k, v in e.items() if k != "event_id"} for e in evs]  # noqa: E731
        self.assertEqual(strip(batch), strip(sorted(closes, key=lambda e: e["start_sec"])))
        opened = set()
        for k, e in acts:
            if k == "open":
                opened.add(e["event_id"])
            else:
                self.assertIn(e["event_id"], opened)
        # 10~20초와 35~40초는 30초 안이라 한 이벤트, 90~100초 따로, 130~380초는 180초에서 끊겨 둘
        self.assertEqual(len(batch), 4)

    def test_tick_closes_without_new_rows(self):
        rows = synth_rows("v.mp4", 25, [(5, 15)])
        t = alarm.AlarmTracker(CFG, "v.mp4", CAM, "m")
        acts = []
        for r in rows:
            acts += t.feed(r)
        self.assertEqual([k for k, _ in acts], ["open"])
        last_hit = max(r["end_sec"] for r in rows if r["p_intrusion"] >= 0.7)
        self.assertEqual(t.tick(last_hit + 29.9), [])         # 아직 병합될 수 있음
        self.assertEqual([k for k, _ in t.tick(last_hit + 30.1)], ["close"])


class BackendTest(unittest.TestCase):
    def setUp(self):
        self.port = free_port()
        self.httpd, self.state = mock_backend.serve(self.port, KEY, {CAM: CONFIG})
        self.tmp = tempfile.mkdtemp()
        self.base = f"http://127.0.0.1:{self.port}"

    def tearDown(self):
        self.httpd.shutdown()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def sender(self, key=KEY, **kw):
        s = Sender(BackendClient(self.base, key), os.path.join(self.tmp, "outbox"), log=lambda m: None,
                   retry_delays=kw.get("retry_delays", (0.01, 0.01, 0.01)),
                   outbox_retry_sec=kw.get("outbox_retry_sec", 0.2))
        s.start()
        return s

    def event_body(self, eid, started="2026-11-07T10:00:00+09:00"):
        return {"event_id": eid, "camera_id": CAM, "zone_id": ZONE, "level": "SUSPECT",
                "action": "INTRUSION_ATTEMPT", "started_at": started, "confidence": 0.9, "model_version": "m"}

    def test_same_post_twice_notifies_once(self):
        s = self.sender()
        eid = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10"
        s.submit(Request("POST", "/api/events", json_body=self.event_body(eid)))
        s.submit(Request("POST", "/api/events", json_body=self.event_body(eid)))
        s.drain(5)
        s.stop()
        self.assertEqual([st for _, st in s.results], [201, 200])
        self.assertEqual(self.state.notifications, [eid])

    def test_outage_goes_to_outbox_then_flushes_in_order(self):
        self.state.fail_next(1000)
        s = self.sender()
        ids = [f"8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a1{i}" for i in range(3)]
        for eid in ids:
            s.submit(Request("POST", "/api/events", json_body=self.event_body(eid)))
            s.submit(Request("PATCH", f"/api/events/{eid}", json_body={"ended_at": "2026-11-07T10:00:30+09:00"}))
        s.drain(10)
        self.assertEqual(s.outbox_size(), 6)
        self.assertEqual(self.state.events, {})
        self.state.fail_next(0)
        for _ in range(50):
            if s.outbox_size() == 0:
                break
            time.sleep(0.1)
        s.stop()
        self.assertEqual(s.outbox_size(), 0)
        self.assertEqual(sorted(self.state.events), sorted(ids))
        self.assertTrue(all(e["status"] == "ENDED" for e in self.state.events.values()))
        ok = [(m, p) for m, p, st, _ in self.state.log if st in (200, 201)]
        self.assertEqual(ok, [(m, p) for eid in ids for m, p in (("POST", "/api/events"), ("PATCH", f"/api/events/{eid}"))])

    def test_outbox_survives_restart(self):
        self.state.fail_next(1000)
        s = self.sender()
        eid = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a20"
        s.submit(Request("POST", "/api/events", json_body=self.event_body(eid)))
        s.drain(5)
        s.stop()
        self.assertEqual(s.outbox_size(), 1)
        self.state.fail_next(0)
        s2 = self.sender()
        for _ in range(50):
            if s2.outbox_size() == 0:
                break
            time.sleep(0.1)
        s2.stop()
        self.assertIn(eid, self.state.events)

    def test_4xx_is_not_retried_or_queued(self):
        s = self.sender(key="wrong-key-0000000000000000000000000")
        s.submit(Request("POST", "/api/events", json_body=self.event_body("8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a30")))
        s.drain(5)
        s.stop()
        self.assertEqual([st for _, st in s.results], [401])
        self.assertEqual(s.outbox_size(), 0)
        self.assertEqual(len(self.state.log), 1)

    def test_missing_clip_file_does_not_kill_sender(self):
        s = self.sender()
        eid = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a40"
        s.submit(Request("POST", "/api/events", json_body=self.event_body(eid)))
        s.submit(Request("POST", f"/api/events/{eid}/clip", file_path=os.path.join(self.tmp, "none.mp4"),
                         form={"clip_started_at": "2026-11-07T09:59:55+09:00", "clip_ended_at": "2026-11-07T10:00:35+09:00"}))
        eid2 = "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a41"
        s.submit(Request("POST", "/api/events", json_body=self.event_body(eid2)))
        s.drain(5)
        alive = s.is_alive()
        s.stop()
        self.assertTrue(alive)
        self.assertEqual([st for _, st in s.results], [201, 0, 201])  # 클립은 버리고 다음 요청은 나감
        self.assertEqual(s.outbox_size(), 0)
        self.assertIn(eid2, self.state.events)

    def test_wrong_worker_key_stops_at_start(self):
        client = BackendClient(self.base, "wrong-key-0000000000000000000000000")
        local = os.path.join(self.tmp, "cfg.json")
        with open(local, "w", encoding="utf-8") as f:
            json.dump(CONFIG, f)
        with self.assertRaises(SystemExit) as cm:
            worker.ConfigSource(client, CAM, local, lambda m: None).load()
        self.assertIn("WORKER_API_KEY", str(cm.exception))
        # 실행 중 갱신에서 401이면 멈추지 않고 지금 설정을 유지
        logs = []
        src = worker.ConfigSource(BackendClient(self.base, KEY), CAM, "", logs.append)
        self.assertTrue(src.load())
        src.client = client
        self.assertFalse(src.load())
        self.assertEqual(src.cfg["camera_id"], CAM)
        self.assertTrue(any("WORKER_API_KEY" in m for m in logs))

    def run_worker(self, extra):
        os.environ["WORKER_API_KEY"] = KEY
        args = ["--backend", self.base, "--camera-id", CAM, "--fast", "--no-heartbeat",
                "--out", os.path.join(self.tmp, "out"), "--outbox", os.path.join(self.tmp, "outbox"),
                "--start-at", "2026-11-07T10:00:00+09:00"] + extra
        return worker.main(args)

    def test_replay_end_to_end_without_clip(self):
        rows = synth_rows("demo.mp4", 120, [(10, 20), (70, 80)])
        path = os.path.join(self.tmp, "windows.csv")
        write_windows(path, rows)
        sink = self.run_worker(["--replay-windows", path, "--replay-video", "demo.mp4"])
        self.assertEqual((sink.n_open, sink.n_close), (2, 2))
        self.assertEqual(len(self.state.events), 2)
        self.assertEqual(len(self.state.notifications), 2)
        for ev in self.state.events.values():
            self.assertEqual(ev["status"], "ENDED")
            self.assertTrue(ev["started_at"] <= ev["ended_at"])
            self.assertEqual(len(ev["patches"]), 1)  # 종료 PATCH 한 번
            self.assertNotIn("confidence", ev["patches"][0])  # 확률이 POST 때와 같으면 보내지 않음
        starts = sorted(ev["started_at"] for ev in self.state.events.values())
        self.assertEqual(starts, ["2026-11-07T10:00:10+09:00", "2026-11-07T10:01:10+09:00"])
        self.assertTrue(all(st < 400 for _, _, st, _ in self.state.log))

    def test_replay_maps_zone_to_camera(self):
        """windows.csv 영역(com5-P1-door)이 카메라에 없으면 카메라의 세대 전용 영역으로 보낸다"""
        rows = synth_rows("demo.mp4", 60, [(10, 20)], zone="com5-P1-door")
        path = os.path.join(self.tmp, "windows.csv")
        write_windows(path, rows)
        sink = self.run_worker(["--replay-windows", path, "--replay-video", "demo.mp4"])
        self.assertEqual((sink.n_open, sink.n_close), (1, 1))
        self.assertEqual([ev["zone_id"] for ev in self.state.events.values()], [ZONE])
        self.assertTrue(all(st < 400 for _, _, st, _ in self.state.log))

    def test_replay_zone_override_must_exist(self):
        rows = synth_rows("demo.mp4", 30, [(5, 10)])
        path = os.path.join(self.tmp, "windows.csv")
        write_windows(path, rows)
        with self.assertRaises(SystemExit):
            self.run_worker(["--replay-windows", path, "--replay-video", "demo.mp4", "--replay-zone", "zone-x"])

    @unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg 없음")
    def test_replay_with_clip_upload(self):
        video = os.path.join(self.tmp, "demo.mp4")
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i",
                        "testsrc=size=1920x1080:rate=30:duration=40", "-pix_fmt", "yuv420p", video], check=True)
        rows = synth_rows("demo.mp4", 40, [(2, 22)])  # 체류 규칙(14초)을 채우도록 20초 감지
        path = os.path.join(self.tmp, "windows.csv")
        write_windows(path, rows)
        self.run_worker(["--replay-windows", path, "--video", video])
        self.assertEqual(len(self.state.clips), 1)
        eid, clip = next(iter(self.state.clips.items()))
        self.assertEqual(clip["head"][4:8], b"ftyp")
        ev = self.state.events[eid]
        # 클립 = 시작 5초 전(영상 0초에서 자름) ~ 끝 5초 후
        self.assertEqual(clip["from"].isoformat(), "2026-11-07T10:00:00+09:00")
        self.assertLessEqual(mock_backend.parse_time(ev["ended_at"]), clip["to"])
        probe = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                                "stream=codec_name,pix_fmt,width,height,r_frame_rate", "-of", "json",
                                os.path.join(self.tmp, "out", "clips", f"{eid}.mp4")],
                               capture_output=True, text=True)
        if probe.returncode == 0:
            st = json.loads(probe.stdout)["streams"][0]
            self.assertEqual((st["codec_name"], st["pix_fmt"], st["width"], st["height"], st["r_frame_rate"]),
                             ("h264", "yuv420p", 1280, 720, "15/1"))

    def test_camera_config_from_backend_then_local_fallback(self):
        logs = []
        client = BackendClient(self.base, KEY)
        src = worker.ConfigSource(client, CAM, "", logs.append)
        self.assertTrue(src.load())
        self.assertEqual(src.source, "백엔드")
        local = os.path.join(self.tmp, "cfg.json")
        with open(local, "w", encoding="utf-8") as f:
            json.dump(CONFIG, f)
        src2 = worker.ConfigSource(client, "cam-unknown", local, logs.append)
        self.assertTrue(src2.load())
        self.assertTrue(src2.source.startswith("로컬"))


if __name__ == "__main__":
    unittest.main()
