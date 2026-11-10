"""AI-7: 백엔드로 보내는 요청 (contracts 1장·3장). 전송은 별도 스레드 하나가 순서대로 한다.

- 인증: 모든 요청에 X-Worker-Key (contracts 1.1). 키는 환경 변수 WORKER_API_KEY로만 받는다
- 순서: 요청을 큐에 넣은 순서(FIFO)대로 보낸다. 같은 event_id의 POST → PATCH → 클립이 뒤바뀌지 않는다 (contracts 1.4)
- 재시도: 네트워크 오류·5xx는 1초·5초·30초 간격으로 3번 더 시도. 그래도 실패하면 outbox 파일에 쌓고,
  그 뒤 요청도 순서를 지키려고 outbox 뒤에 붙인다. 30초마다 outbox 맨 앞부터 다시 보낸다
- 4xx는 다시 보내도 같아서 재시도하지 않고 로그만 남긴다 (contracts 1.4)
- outbox는 inference/outbox/outbox.jsonl. 워커를 다시 켜면 남은 요청부터 보낸다
- 로그에 워커 키를 남기지 않는다
"""
import json
import os
import queue
import threading
import time

import requests

RETRY_DELAYS = (1, 5, 30)
OUTBOX_RETRY_SEC = 30
TIMEOUT = (5, 30)  # (연결, 읽기) 초. 클립 업로드가 있어 읽기는 넉넉히


class Request:
    """보낼 요청 하나. JSON 본문 또는 multipart(클립 파일 경로 + 폼 값)"""

    def __init__(self, method, path, json_body=None, file_path=None, form=None, event_id=None, label=""):
        self.method, self.path = method, path
        self.json_body, self.file_path, self.form = json_body, file_path, form
        self.event_id, self.label = event_id, label or f"{method} {path}"

    def to_dict(self):
        return {"method": self.method, "path": self.path, "json": self.json_body, "file": self.file_path,
                "form": self.form, "event_id": self.event_id, "label": self.label}

    @classmethod
    def from_dict(cls, d):
        return cls(d["method"], d["path"], d.get("json"), d.get("file"), d.get("form"), d.get("event_id"),
                   d.get("label", ""))


class BackendClient:
    """동기 호출 (카메라 설정 조회처럼 바로 결과가 필요한 것). 전송 큐는 Sender"""

    def __init__(self, base_url, worker_key, session=None):
        if not worker_key:
            raise SystemExit("WORKER_API_KEY 환경 변수가 필요해요 (contracts 1.1). 레포에는 키를 넣지 마세요")
        self.base = base_url.rstrip("/")
        self.session = session or requests.Session()
        self.session.headers.update({"X-Worker-Key": worker_key})

    def call(self, req):
        """한 번 보낸다 → (상태 코드, 본문). 네트워크 오류면 (None, 오류 이름).
        보낼 파일을 못 열면 (0, 이유): 다시 보내도 같으므로 4xx처럼 버리고 로그만 남긴다"""
        url = self.base + req.path
        try:
            if req.file_path:
                with open(req.file_path, "rb") as f:
                    files = {"file": (os.path.basename(req.file_path), f, "video/mp4")}
                    r = self.session.request(req.method, url, files=files, data=req.form or {}, timeout=TIMEOUT)
            else:
                r = self.session.request(req.method, url, json=req.json_body, timeout=TIMEOUT)
        except requests.RequestException as e:
            return None, type(e).__name__
        except OSError as e:
            return 0, f"파일을 열 수 없음 ({type(e).__name__}: {req.file_path})"
        try:
            body = r.json()
        except ValueError:
            body = r.text[:300]
        return r.status_code, body

    def get_json(self, path):
        return self.get_json_status(path)[1]

    def get_json_status(self, path):
        """→ (상태 코드, dict 또는 None)"""
        status, body = self.call(Request("GET", path))
        return status, (body if status == 200 and isinstance(body, dict) else None)


def is_retryable(status):
    return status is None or status >= 500


class Sender(threading.Thread):
    """요청 큐를 순서대로 보내는 스레드. submit()은 바로 돌아온다"""

    def __init__(self, client, outbox_dir, log=print, retry_delays=RETRY_DELAYS, outbox_retry_sec=OUTBOX_RETRY_SEC):
        super().__init__(daemon=True, name="backend-sender")
        self.client, self.log = client, log
        self.retry_delays, self.outbox_retry_sec = retry_delays, outbox_retry_sec
        os.makedirs(outbox_dir, exist_ok=True)
        self.outbox_path = os.path.join(outbox_dir, "outbox.jsonl")
        self.q = queue.Queue()
        self.stop_flag = threading.Event()
        self.lock = threading.Lock()
        self.results = []  # (label, status) 기록 (테스트·요약용)
        n = len(self._load_outbox())
        if n:
            self.log(f"[outbox] 지난 실행에서 못 보낸 요청 {n}건부터 보내요")

    # ---- outbox 파일 (요청 순서 유지)
    def _load_outbox(self):
        if not os.path.exists(self.outbox_path):
            return []
        with open(self.outbox_path, encoding="utf-8") as f:
            return [Request.from_dict(json.loads(line)) for line in f if line.strip()]

    def _save_outbox(self, reqs):
        tmp = self.outbox_path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            for r in reqs:
                f.write(json.dumps(r.to_dict(), ensure_ascii=False) + "\n")
        os.replace(tmp, self.outbox_path)

    def _append_outbox(self, req):
        with open(self.outbox_path, "a", encoding="utf-8") as f:
            f.write(json.dumps(req.to_dict(), ensure_ascii=False) + "\n")

    def outbox_size(self):
        return len(self._load_outbox())

    # ---- 보내기
    def submit(self, req):
        self.q.put(req)

    def _send_with_retry(self, req):
        """→ "ok" | "dropped"(4xx) | "failed"(재시도 다 실패)"""
        status, body = self.client.call(req)
        for delay in self.retry_delays:
            if not is_retryable(status):
                break
            if self.stop_flag.wait(delay):
                break
            status, body = self.client.call(req)
        self.results.append((req.label, status))
        if status is not None and 200 <= status < 300:
            return "ok"
        if status is not None and status < 500:
            self.log(f"[전송] {req.label} → {status} 재시도 안 함: {body}")
            return "dropped"
        self.log(f"[전송] {req.label} 실패({status if status else body}) → outbox에 쌓음")
        return "failed"

    def _flush_outbox(self):
        """outbox 맨 앞부터 보낸다. 다 비우면 True"""
        pending = self._load_outbox()
        while pending:
            res = self._send_with_retry(pending[0]) if self.retry_delays else self._once(pending[0])
            if res == "failed":
                self._save_outbox(pending)
                return False
            pending.pop(0)
            self._save_outbox(pending)
        return True

    def _once(self, req):
        status, body = self.client.call(req)
        self.results.append((req.label, status))
        if status is not None and 200 <= status < 300:
            return "ok"
        return "dropped" if status is not None and status < 500 else "failed"

    def run(self):
        last_try = 0.0
        while not self.stop_flag.is_set():
            # outbox가 남아 있으면 그게 먼저 (순서 유지)
            if os.path.exists(self.outbox_path) and self.outbox_size():
                if time.time() - last_try >= self.outbox_retry_sec or last_try == 0.0:
                    last_try = time.time()
                    if self._flush_outbox():
                        self.log("[outbox] 쌓인 요청을 모두 보냈어요")
                # outbox가 안 비었으면 새 요청도 뒤에 붙인다
                if self.outbox_size():
                    try:
                        req = self.q.get(timeout=0.5)
                    except queue.Empty:
                        continue
                    self._append_outbox(req)
                    self.q.task_done()
                    continue
            try:
                req = self.q.get(timeout=0.5)
            except queue.Empty:
                continue
            try:
                if self._send_with_retry(req) == "failed":
                    self._append_outbox(req)
                    last_try = time.time()
            except Exception as e:  # 예상 못 한 오류에도 전송 스레드가 죽지 않게 (뒤 요청이 멈추므로)
                self.log(f"[전송] {req.label} 처리 중 오류로 버림: {type(e).__name__}: {e}")
            finally:
                self.q.task_done()

    def drain(self, timeout=60):
        """큐가 빌 때까지 기다린다(종료 전). outbox에 남은 것은 다음 실행에 보낸다"""
        end = time.time() + timeout
        while time.time() < end:
            if self.q.unfinished_tasks == 0:
                return True
            time.sleep(0.2)
        return False

    def stop(self):
        self.stop_flag.set()
