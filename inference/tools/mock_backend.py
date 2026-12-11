"""AI-7 확인용 목업 백엔드: contracts 1·3장 규칙대로 워커 요청을 검사하고 기록한다 (표준 라이브러리만)

    python inference/tools/mock_backend.py --port 8099 --key test-key --config inference/config/com5-P1.json

검사: X-Worker-Key(401), 시각 형식(초 단위 +09:00), event_id 소문자 UUID v4, 필수 필드·enum, 영역–카메라(400),
POST 같은 event_id면 200(알림 다시 안 함), PATCH 규칙(ended_at ≥ started_at, ENDED에서 다른 ended_at이면 409,
confidence는 최댓값만), 클립 multipart(file·clip_started_at·clip_ended_at, 50MB), 카메라 설정 GET, heartbeat 204.
장애 흉내: fail_next(n)이면 다음 n개 요청에 503.
실제 백엔드 대신이 아니라 워커가 계약을 지키는지 보는 용도다.
"""
import argparse
import json
import re
import threading
import time
from datetime import datetime
from email.parser import BytesParser
from email.policy import default as email_policy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TIME_RE = re.compile(r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\+09:00$")
UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
LEVELS = {"CAUTION", "SUSPECT"}
ACTIONS = {"INTRUSION_ATTEMPT", "DOOR_TAMPERING", "REPEATED_KNOCKING", "LOITERING", "WALL_CLIMBING"}
SUSPECT_ACTIONS = {"INTRUSION_ATTEMPT", "DOOR_TAMPERING", "REPEATED_KNOCKING", "WALL_CLIMBING"}  # contracts 4장 기본 등급 SUSPECT
MAX_CLIP = 50 * 1024 * 1024


class MockState:
    def __init__(self, key, configs):
        self.key = key
        self.configs = configs  # camera_id → config dict
        self.events = {}
        self.log = []  # (method, path, status, code)
        self.notifications = []  # 알림을 보냈을 event_id (새 SUSPECT POST, CAUTION → SUSPECT 상향)
        self.clips = {}
        self.heartbeats = []
        self.fail_remaining = 0
        self.lock = threading.Lock()

    def fail_next(self, n):
        with self.lock:
            self.fail_remaining = n


def parse_time(s):
    if not isinstance(s, str) or not TIME_RE.match(s):
        return None
    return datetime.fromisoformat(s)


def make_handler(state):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def _send(self, status, body=None, code=None):
            state.log.append((self.command, self.path, status, code))
            self.send_response(status)
            if body is not None:
                data = json.dumps(body, ensure_ascii=False).encode()
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
            else:
                self.send_header("Content-Length", "0")
                self.end_headers()

        def _err(self, status, code, msg):
            self._send(status, {"code": code, "message": msg}, code)

        def _body(self):
            n = int(self.headers.get("Content-Length") or 0)
            return self.rfile.read(n) if n else b""

        def _pre(self):
            with state.lock:
                if state.fail_remaining > 0:
                    state.fail_remaining -= 1
                    self._body()
                    self._err(503, "INTERNAL_ERROR", "목업 장애")
                    return False
            if self.headers.get("X-Worker-Key") != state.key:
                self._body()
                self._err(401, "UNAUTHORIZED", "워커 키 없음 또는 불일치")
                return False
            return True

        def do_GET(self):
            if not self._pre():
                return
            m = re.match(r"^/api/cameras/([^/]+)/config$", self.path)
            if m and m.group(1) in state.configs:
                return self._send(200, state.configs[m.group(1)])
            return self._err(404, "NOT_FOUND", "없는 카메라")

        def do_POST(self):
            if not self._pre():
                return
            if self.path == "/api/events":
                return self._create()
            m = re.match(r"^/api/events/([^/]+)/clip$", self.path)
            if m:
                return self._clip(m.group(1))
            m = re.match(r"^/api/cameras/([^/]+)/heartbeat$", self.path)
            if m:
                body = json.loads(self._body() or b"{}")
                lf = body.get("last_frame_at")
                if lf is not None and parse_time(lf) is None:
                    return self._err(400, "INVALID_REQUEST", "last_frame_at 형식")
                state.heartbeats.append(body)
                return self._send(204)
            return self._err(404, "NOT_FOUND", self.path)

        def _create(self):
            try:
                b = json.loads(self._body())
            except ValueError:
                return self._err(400, "INVALID_REQUEST", "JSON 아님")
            need = ["event_id", "camera_id", "zone_id", "level", "action", "started_at", "confidence", "model_version"]
            miss = [k for k in need if b.get(k) is None]
            if miss:
                return self._err(400, "INVALID_REQUEST", f"필수 필드 없음 {miss}")
            if not UUID_RE.match(b["event_id"]):
                return self._err(400, "INVALID_REQUEST", "event_id는 소문자 UUID v4")
            if b["level"] not in LEVELS or b["action"] not in ACTIONS:
                return self._err(400, "INVALID_REQUEST", "level·action enum")
            if parse_time(b["started_at"]) is None:
                return self._err(400, "INVALID_REQUEST", "started_at 형식(초 단위 +09:00)")
            if not (0 <= float(b["confidence"]) <= 1):
                return self._err(400, "INVALID_REQUEST", "confidence 0~1")
            if "ended_at" in b or "clip_url" in b:
                return self._err(400, "INVALID_REQUEST", "ended_at·clip_url은 보내지 않음")
            cfg = state.configs.get(b["camera_id"])
            if cfg is None:
                return self._err(404, "NOT_FOUND", "없는 카메라")
            if b["zone_id"] not in {z["zone_id"] for z in cfg["zones"]}:
                return self._err(400, "ZONE_CAMERA_MISMATCH", "영역이 카메라에 속하지 않음")
            with state.lock:
                ev = state.events.get(b["event_id"])
                if ev is not None:
                    return self._send(200, {"event_id": b["event_id"], "status": ev["status"]})
                state.events[b["event_id"]] = {**b, "status": "OPEN", "ended_at": None}
                if b["level"] == "SUSPECT":
                    state.notifications.append(b["event_id"])
            return self._send(201, {"event_id": b["event_id"], "status": "OPEN"})

        def do_PATCH(self):
            if not self._pre():
                return
            m = re.match(r"^/api/events/([^/]+)$", self.path)
            if not m:
                return self._err(404, "NOT_FOUND", self.path)
            try:
                b = json.loads(self._body())
            except ValueError:
                return self._err(400, "INVALID_REQUEST", "JSON 아님")
            with state.lock:
                ev = state.events.get(m.group(1))
                if ev is None:
                    return self._err(404, "NOT_FOUND", "없는 이벤트")
                ended = b.get("ended_at")
                if ended is not None:
                    if parse_time(ended) is None:
                        return self._err(400, "INVALID_REQUEST", "ended_at 형식(초 단위 +09:00)")
                    if parse_time(ended) < parse_time(ev["started_at"]):
                        return self._err(400, "INVALID_REQUEST", "ended_at < started_at")
                    if ev["status"] == "ENDED" and ended != ev["ended_at"]:
                        return self._err(409, "EVENT_ENDED", "종료된 이벤트")
                if "level" in b and ev["status"] == "ENDED":
                    return self._err(409, "EVENT_ENDED", "종료된 이벤트 등급 변경")
                # 등급 상향 (contracts 3.2): level SUSPECT와 기본 등급 SUSPECT인 action을 함께. 내리기·action만은 400
                upgrade = False
                if "level" in b:
                    if b["level"] != "SUSPECT":
                        return self._err(400, "INVALID_REQUEST", "level: 내리는 요청은 안 됨")
                    act = b.get("action")
                    if ev["level"] == "CAUTION":
                        if act not in SUSPECT_ACTIONS:
                            return self._err(400, "INVALID_REQUEST", "action: 상향에는 SUSPECT 행동을 같이")
                        upgrade = True
                    elif act is not None and act != ev["action"]:
                        return self._err(400, "INVALID_REQUEST", "action: 이미 SUSPECT인 이벤트의 action은 못 바꿈")
                elif "action" in b:
                    return self._err(400, "INVALID_REQUEST", "action: level 없이 action만")
                if upgrade:
                    ev["level"], ev["action"] = "SUSPECT", b["action"]
                    state.notifications.append(ev["event_id"])
                if ended is not None:
                    ev["ended_at"], ev["status"] = ended, "ENDED"
                if b.get("confidence") is not None:
                    ev["confidence"] = max(float(ev["confidence"]), float(b["confidence"]))
                ev.setdefault("patches", []).append(b)
            return self._send(200, {"event_id": m.group(1), "status": ev["status"]})

        def _clip(self, event_id):
            n = int(self.headers.get("Content-Length") or 0)
            if n > MAX_CLIP + 1024 * 1024:
                self._body()
                return self._err(413, "PAYLOAD_TOO_LARGE", "클립 50MB 초과")
            ctype = self.headers.get("Content-Type", "")
            if not ctype.startswith("multipart/form-data"):
                self._body()
                return self._err(400, "INVALID_REQUEST", "multipart/form-data 아님")
            raw = self._body()
            msg = BytesParser(policy=email_policy).parsebytes(
                f"Content-Type: {ctype}\r\nMIME-Version: 1.0\r\n\r\n".encode() + raw)
            parts = {p.get_param("name", header="content-disposition"): p for p in msg.iter_parts()}
            if "file" not in parts or "clip_started_at" not in parts or "clip_ended_at" not in parts:
                return self._err(400, "INVALID_REQUEST", f"파트 없음 {list(parts)}")
            a = parse_time(parts["clip_started_at"].get_content().strip())
            b = parse_time(parts["clip_ended_at"].get_content().strip())
            if a is None or b is None or b < a:
                return self._err(400, "INVALID_REQUEST", "clip_started_at·clip_ended_at")
            with state.lock:
                if event_id not in state.events:
                    return self._err(404, "NOT_FOUND", "없는 이벤트")
                data = parts["file"].get_content()
                state.clips[event_id] = {"bytes": len(data), "head": bytes(data[:12]), "from": a, "to": b}
            return self._send(201, {"event_id": event_id, "clip_ready": True})

    return Handler


def serve(port, key, configs):
    state = MockState(key, configs)
    httpd = ThreadingHTTPServer(("127.0.0.1", port), make_handler(state))
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd, state


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8099)
    ap.add_argument("--key", required=True)
    ap.add_argument("--config", nargs="+", required=True, help="contracts 3.4 형식 카메라 설정 JSON (camera_id로 응답)")
    ap.add_argument("--camera-id", default="", help="설정 파일의 camera_id 대신 이 id로 응답 (예: cam-01)")
    args = ap.parse_args()
    configs = {}
    for p in args.config:
        with open(p, encoding="utf-8") as f:
            c = json.load(f)
        configs[args.camera_id or c["camera_id"]] = {**c, "camera_id": args.camera_id or c["camera_id"]}
    httpd, state = serve(args.port, args.key, configs)
    print(f"목업 백엔드 http://127.0.0.1:{args.port} (카메라 {list(configs)}) Ctrl+C로 끝")
    try:
        while True:  # Windows에서는 타임아웃 없는 wait()가 Ctrl+C를 막아서 짧게 끊어 기다린다
            time.sleep(0.5)
    except KeyboardInterrupt:
        print(f"이벤트 {len(state.events)}, 알림 {len(state.notifications)}, 클립 {len(state.clips)}, "
              f"heartbeat {len(state.heartbeats)}")


if __name__ == "__main__":
    main()
