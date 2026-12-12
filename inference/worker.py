"""AI-7 AI 워커: 파이프라인 결과를 백엔드로 보낸다 (contracts 2장·3장, REST로만 연동 D-13)

두 가지 모드
  - 실시간(--video): 녹화 영상을 CCTV처럼 재생하며 프레임마다 검출·포즈 → 3.2초 구간 분류 → 경보 → 전송 (D-14 시연 방식)
  - 재생(--replay-windows): AI-6이 미리 만든 windows.csv로 같은 경보·전송을 원래 시간 간격대로 다시 한다.
    GPU 없이 실제 텔레그램 알림까지 보여 줄 수 있다(작업 명세 AI-7 시연용). --video를 같이 주면 클립도 자른다

보내는 것
  - 조건을 처음 채우면 POST /api/events (SUSPECT, INTRUSION_ATTEMPT 또는 WALL_CLIMBING)
  - [Should, alarm.caution_sec > 0] 문 앞 체류가 caution_sec를 넘으면 POST (CAUTION, LOITERING).
    그 이벤트가 SUSPECT 조건을 채우면 같은 event_id로 PATCH {level: SUSPECT, action} (contracts 3.2, action은 꼭 같이)
    재생 모드에서는 --replay-frames(rescore_poses.py의 features_frames.csv)가 있어야 CAUTION을 판단한다
  - 마지막 감지 후 30초 동안 재감지가 없으면 PATCH /api/events/{event_id} 한 번 (ended_at = 마지막 감지 시각, 최종 confidence)
  - 이어서 클립(시작 5초 전 ~ 끝 5초 후) POST /api/events/{event_id}/clip
  - 60초마다 heartbeat (Should. 백엔드에 아직 없으면 첫 실패만 로그)
  - 시작할 때와 5분마다 GET /api/cameras/{camera_id}/config. 실패하면 로컬 설정 파일(--camera-config)
시각: 재생 시작 시각 + 영상 안 초를 한국 시간(+09:00) 초 단위로 (contracts 1.2)

사용 예 (PowerShell, 레포 루트)
  $env:WORKER_API_KEY = "<백엔드 .env와 같은 값>"
  python inference/worker.py --backend http://localhost:8080 --camera-id cam-01 --camera-config inference/config/com5-P1.json --video C:/p_project/COM_5/P1/COM5_P1_I1-A18_lit_01.mp4
  python inference/worker.py --backend http://<EC2 주소> --camera-id cam-01 --replay-windows C:/p_project/ai6_com5/windows.csv --video <같은 영상> --speed 1
  python inference/worker.py --dry-run ...   # 백엔드 없이 보낼 요청만 출력
"""
import argparse
import csv
import json
import os
import queue
import sys
import threading
import time
from collections import deque
from datetime import datetime, timedelta, timezone

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from alarm import AlarmTracker  # noqa: E402
from backend_client import BackendClient, Request, Sender  # noqa: E402

KST = timezone(timedelta(hours=9))
WORKER_VERSION = "0.1.0"
CONFIG_REFRESH_SEC = 300
HEARTBEAT_SEC = 60


def iso(dt):
    """contracts 1.2: 초 단위, +09:00"""
    return dt.astimezone(KST).replace(microsecond=0).isoformat()


class Clock:
    """영상 안 초 → 실제 시각. --speed로 빨리 돌려도 보내는 시각은 영상 시간 기준"""

    def __init__(self, start=None, speed=1.0, realtime=True):
        self.fixed = start is not None
        self.base = (start or datetime.now(KST)).replace(microsecond=0)
        self.wall0 = time.monotonic()
        self.speed, self.realtime = speed, realtime

    def restart(self):
        """영상 0초 = 지금. 모델 로드가 끝난 뒤 부른다 (안 그러면 로드 시간만큼 시각이 앞당겨지고 처음 몇 초를 기다리지 않음).
        --start-at으로 정한 시각은 그대로 두고 대기 기준만 맞춘다"""
        if not self.fixed:
            self.base = datetime.now(KST).replace(microsecond=0)
        self.wall0 = time.monotonic()

    def at(self, sec):
        return self.base + timedelta(seconds=float(sec))

    def wait_until(self, sec, stop=None):
        """영상 sec초에 맞춰 기다린다 (실시간 재생). --fast면 기다리지 않음"""
        if not self.realtime:
            return
        delay = self.wall0 + sec / self.speed - time.monotonic()
        if delay > 0:
            if stop is not None:
                stop.wait(delay)
            else:
                time.sleep(delay)


class ConfigSource:
    """카메라 설정 (contracts 3.4): 백엔드 → 실패하면 로컬 파일. 5분마다 다시 읽고 updated_at이 바뀌면 교체"""

    def __init__(self, client, camera_id, local_path, log):
        self.client, self.camera_id, self.local_path, self.log = client, camera_id, local_path, log
        self.cfg, self.source, self.loaded_at = None, None, 0.0

    def _validate(self, cfg):
        for z in cfg.get("zones", []):
            r = z["rect"]
            if not all(0 <= r[k] <= 1 for k in ("x", "y", "width", "height")):
                raise ValueError(f"{z['zone_id']}: rect 좌표는 0~1이어야 해요")
        return cfg

    def load(self):
        """→ 바뀌었으면 True"""
        self.loaded_at = time.monotonic()
        cfg, source = None, None
        if self.client is not None:
            status, cfg = self.client.get_json_status(f"/api/cameras/{self.camera_id}/config")
            source = "백엔드"
            if status in (401, 403):
                msg = (f"백엔드가 워커 키를 거부했어요({status}). WORKER_API_KEY가 백엔드 .env 값과 같은지 확인하세요. "
                       "이대로면 이벤트가 하나도 저장되지 않아요")
                if self.cfg is None:
                    raise SystemExit(msg)  # 시작할 때는 멈춘다 (로컬 설정으로 넘어가면 알림이 조용히 안 감)
                self.log(f"[설정] {msg}")
                return False
        if cfg is None and self.local_path:
            with open(self.local_path, encoding="utf-8") as f:
                cfg = json.load(f)
            source = f"로컬 {os.path.basename(self.local_path)}"
        if cfg is None:
            if self.cfg is None:
                raise SystemExit(f"카메라 설정을 못 읽었어요 ({self.camera_id}). 백엔드 주소·키나 --camera-config를 확인하세요")
            return False
        cfg = self._validate(cfg)
        changed = self.cfg is None or cfg.get("updated_at") != self.cfg.get("updated_at") or source != self.source
        if changed:
            self.log(f"[설정] {source}: 영역 {[z['zone_id'] for z in cfg.get('zones', [])]} (updated_at {cfg.get('updated_at')})")
        self.cfg, self.source = cfg, source
        return changed

    def due(self):
        return time.monotonic() - self.loaded_at >= CONFIG_REFRESH_SEC


class EventSink:
    """경보 이벤트 → 백엔드 요청. open이면 POST, close면 PATCH 한 번 + 클립"""

    def __init__(self, sender, clock, camera_id, clipper, log, record_path=None):
        self.sender, self.clock, self.camera_id = sender, clock, camera_id
        self.clipper, self.log = clipper, log
        self.record_path = record_path
        self.started = {}  # event_id → started_at 문자열 (PATCH에서 ended_at ≥ started_at 보장)
        self.sent_conf = {}  # event_id → POST로 보낸 confidence (바뀌었을 때만 PATCH에 넣음, contracts 3.2)
        self.n_open = self.n_close = self.n_upgrade = 0

    def _record(self, kind, body):
        if self.record_path:
            with open(self.record_path, "a", encoding="utf-8") as f:
                f.write(json.dumps({"kind": kind, "at": iso(datetime.now(KST)), **body}, ensure_ascii=False) + "\n")

    def handle(self, actions):
        for kind, ev in actions:
            {"open": self.on_open, "upgrade": self.on_upgrade, "close": self.on_close}[kind](ev)

    def on_open(self, ev):
        started = iso(self.clock.at(ev["start_sec"]))
        self.started[ev["event_id"]] = started
        self.sent_conf[ev["event_id"]] = round(float(ev["max_prob"]), 3)
        body = {"event_id": ev["event_id"], "camera_id": self.camera_id, "zone_id": ev["zone_id"],
                "level": ev["level"], "action": ev["action"], "started_at": started,
                "confidence": round(float(ev["max_prob"]), 3), "model_version": ev["model_version"],
                "debug": {"track_id": 1, "video": ev["video"], "alert_sec": ev["alert_sec"]}}
        self.sender.submit(Request("POST", "/api/events", json_body=body, event_id=ev["event_id"],
                                   label=f"POST 이벤트 {ev['event_id'][:8]}"))
        self.n_open += 1
        self._record("open", body)
        self.log(f"[이벤트] 열림 {ev['event_id'][:8]} {ev['zone_id']} {ev['action']} 시작 {started} "
                 f"(영상 {ev['start_sec']:.1f}초, 알림 {ev['alert_sec']:.1f}초, 확률 {ev['max_prob']:.2f})")

    def on_upgrade(self, ev):
        """CAUTION → SUSPECT: level과 action을 함께 보낸다 (action 없거나 LOITERING이면 백엔드 400, contracts 3.2)"""
        eid = ev["event_id"]
        body = {"level": ev["level"], "action": ev["action"]}
        conf = round(float(ev["max_prob"]), 3)
        if self.sent_conf.get(eid) != conf:
            body["confidence"] = conf
            self.sent_conf[eid] = conf
        self.sender.submit(Request("PATCH", f"/api/events/{eid}", json_body=body, event_id=eid,
                                   label=f"PATCH 상향 {eid[:8]}"))
        self.n_upgrade += 1
        self._record("upgrade", {"event_id": eid, **body})
        self.log(f"[이벤트] 상향 {eid[:8]} CAUTION → {ev['level']} {ev['action']} (영상 {ev['end_sec']:.1f}초, "
                 f"확률 {ev['max_prob']:.2f})")

    def on_close(self, ev):
        started = self.started.pop(ev["event_id"], iso(self.clock.at(ev["start_sec"])))
        ended = max(iso(self.clock.at(ev["end_sec"])), started)  # 같은 형식이라 문자열 비교 = 시각 비교
        body = {"ended_at": ended}
        conf = round(float(ev["max_prob"]), 3)
        if self.sent_conf.pop(ev["event_id"], None) != conf:
            body["confidence"] = conf
        self.sender.submit(Request("PATCH", f"/api/events/{ev['event_id']}", json_body=body, event_id=ev["event_id"],
                                   label=f"PATCH 종료 {ev['event_id'][:8]}"))
        self.n_close += 1
        self._record("close", {"event_id": ev["event_id"], **body})
        self.log(f"[이벤트] 닫힘 {ev['event_id'][:8]} 끝 {ended} (영상 {ev['end_sec']:.1f}초, 구간 {ev['n_windows']}개)")
        if self.clipper is not None:
            self.clipper.submit(ev)


class Clipper(threading.Thread):
    """종료된 이벤트의 클립을 잘라 업로드 요청을 큐에 넣는다 (ffmpeg가 몇 초 걸려서 따로 돈다)"""

    def __init__(self, sender, clock, video_path, duration_sec, width, height, out_dir, log):
        super().__init__(daemon=True, name="clipper")
        self.sender, self.clock, self.video = sender, clock, video_path
        self.duration, self.width, self.height = duration_sec, width, height
        self.out_dir, self.log = out_dir, log
        self.q = queue.Queue()

    def submit(self, ev):
        self.q.put(ev)

    def run(self):
        from clip import cut_clip
        while True:
            ev = self.q.get()
            if ev is None:
                self.q.task_done()
                return
            path = os.path.join(self.out_dir, f"{ev['event_id']}.mp4")
            try:
                a, b, size = cut_clip(self.video, path, ev["start_sec"], ev["end_sec"], self.duration,
                                      self.width, self.height)
                form = {"clip_started_at": iso(self.clock.at(a)), "clip_ended_at": iso(self.clock.at(b))}
                self.sender.submit(Request("POST", f"/api/events/{ev['event_id']}/clip", file_path=path, form=form,
                                           event_id=ev["event_id"], label=f"클립 {ev['event_id'][:8]}"))
                self.log(f"[클립] {ev['event_id'][:8]} 영상 {a:.1f}~{b:.1f}초 {size / 1e6:.1f}MB")
            except Exception as e:  # 클립이 없어도 이벤트·알림은 그대로 (contracts 2장)
                self.log(f"[클립] {ev['event_id'][:8]} 실패: {e}")
            self.q.task_done()

    def finish(self, timeout=120):
        self.q.put(None)
        self.join(timeout)


class Heartbeat(threading.Thread):
    """60초마다 수신 상태 보고 (contracts 3.5, Should). 실시간 상태라 outbox에 쌓지 않는다"""

    def __init__(self, client, camera_id, clock, log):
        super().__init__(daemon=True, name="heartbeat")
        self.client, self.camera_id, self.clock, self.log = client, camera_id, clock, log
        self.stop_flag = threading.Event()
        self.last_frame_sec = None
        self.frames = deque()  # 최근 프레임의 실제 시각 (fps 계산)
        self.warned = False

    def frame(self, sec):
        self.last_frame_sec = sec
        now = time.monotonic()
        self.frames.append(now)
        while self.frames and now - self.frames[0] > HEARTBEAT_SEC:
            self.frames.popleft()

    def body(self):
        if self.last_frame_sec is None:
            return {"last_frame_at": None, "fps": None, "worker_version": WORKER_VERSION}
        now = time.monotonic()
        recent = [t for t in self.frames if now - t <= HEARTBEAT_SEC]
        fps = round(len(recent) / HEARTBEAT_SEC, 1) if recent else 0
        return {"last_frame_at": iso(self.clock.at(self.last_frame_sec)), "fps": fps, "worker_version": WORKER_VERSION}

    def run(self):
        while not self.stop_flag.is_set():
            status, body = self.client.call(Request("POST", f"/api/cameras/{self.camera_id}/heartbeat",
                                                    json_body=self.body()))
            if not (status and 200 <= status < 300):
                if not self.warned:
                    self.log(f"[heartbeat] 실패({status}): {body} (Should, 계속 진행)")
                    self.warned = True
            elif self.warned:
                self.log("[heartbeat] 다시 정상")
                self.warned = False
            self.stop_flag.wait(HEARTBEAT_SEC)


class DryRunClient:
    """--dry-run: 백엔드 없이 요청을 출력만 하고 성공으로 친다"""

    def __init__(self, log):
        self.log = log

    def call(self, req):
        body = req.json_body if req.json_body is not None else {"file": req.file_path, **(req.form or {})}
        self.log(f"[dry-run] {req.method} {req.path} {json.dumps(body, ensure_ascii=False)}")
        return (201 if req.method == "POST" else 200), {}

    def get_json(self, path):
        return None


class DoorZone:
    """프레임마다 '문 앞' 여부 (rescore_poses.features의 door_zone과 같은 계산, #89):
    발 위치(박스 아래쪽 가운데)와 도어락(16번째 점) 거리 ÷ 몸통 길이 < k. 몸통 = 최근 torso_sec 관측값 중앙값"""

    def __init__(self, k, torso_frames):
        self.k = float(k)
        self.raw = deque(maxlen=max(1, int(torso_frames)))

    def __call__(self, kp, box):
        import numpy as np
        neck, hip, door = kp[1], kp[8], kp[15]
        self.raw.append(float(np.linalg.norm(neck - hip)))  # 둘 중 하나라도 NaN이면 NaN
        valid = [v for v in self.raw if v == v and v > 1]
        if box is None or not valid or np.isnan(door).any():
            return False
        foot = np.array([(box[0] + box[2]) / 2, box[3]])
        return bool(np.linalg.norm(foot - door) / float(np.median(valid)) < self.k)


# ---- 입력: 실시간 영상 / windows.csv 재생

def run_live(args, settings, cfg_src, sink, tracker_factory, clock, heartbeat, log, stop):
    """녹화 영상을 CCTV처럼: 프레임 → 포즈 → 3.2초 구간마다 분류 → 경보"""
    from classifier import Classifier
    from perception import Perception, zone_rects_px
    from video_io import VideoReader

    reader = VideoReader(args.video, settings["video"]["target_fps"])
    w = settings["window"]
    win, stride, max_gap = w["size"], w["stride"], w["max_gap"]
    mcfg = dict(settings["model"])
    if args.model:
        mcfg["checkpoint"] = args.model
    elif not os.path.isabs(mcfg["checkpoint"]):
        mcfg["checkpoint"] = os.path.join(HERE, "..", mcfg["checkpoint"])
    classifier = Classifier(mcfg, settings["detector"]["device"])
    perception = Perception(settings["detector"])
    zones = zone_rects_px(cfg_src.cfg, reader.width, reader.height)
    perception.reset(zones)  # 도어락 영역이 하나면 처음부터 도어락을 넣는다 (#71)
    name = os.path.basename(args.video)
    tracker = tracker_factory(name, classifier.version)
    buf_t, buf_f, buf_kp, buf_z = (deque(maxlen=win) for _ in range(4))
    clock.restart()
    t_wall = time.monotonic()
    log(f"[실시간] {name} {reader.width}x{reader.height} {reader.duration_sec:.0f}초, 모델 {classifier.version}, "
        f"시작 시각 {iso(clock.base)}")
    acfg = settings["alarm"]
    door_zone = None
    if float(acfg.get("caution_sec") or 0) > 0:
        door_zone = DoorZone(acfg.get("door_k", 3.0), round(acfg.get("torso_sec", 1.0) * settings["video"]["target_fps"]))
        log(f"[주의] CAUTION 켜짐: 문 앞 {acfg['caution_sec']}초 (몸통 × {door_zone.k})")
    try:
        _live_loop(reader, clock, stop, cfg_src, perception, classifier, tracker, sink, heartbeat, name,
                   win, stride, max_gap, buf_t, buf_f, buf_kp, buf_z, zones_holder=[zones], door_zone=door_zone)
    except KeyboardInterrupt:
        log("[중지] Ctrl+C: 열린 이벤트를 닫고 남은 요청을 보낸 뒤 끝내요")
        stop.set()
    sink.handle(tracker.flush())
    el = time.monotonic() - t_wall
    log(f"[실시간] 끝: {el:.0f}초 걸림 (영상 {reader.duration_sec:.0f}초)")
    return reader.duration_sec, reader.width, reader.height


def _live_loop(reader, clock, stop, cfg_src, perception, classifier, tracker, sink, heartbeat, name,
               win, stride, max_gap, buf_t, buf_f, buf_kp, buf_z, zones_holder, door_zone=None):
    import numpy as np
    from classifier import build_windows, window_rows
    from perception import zone_rects_px
    zones = zones_holder[0]
    n = 0
    for t, i, frame in reader.frames():
        if stop.is_set():
            break
        clock.wait_until(t, stop)
        if cfg_src.due() and cfg_src.load():
            zones = zone_rects_px(cfg_src.cfg, reader.width, reader.height)
            perception.set_zones(zones)
        kp, box, zone = perception(frame, zones)
        if door_zone is not None:
            sink.handle(tracker.feed_presence(t, zone["zone_id"] if zone else "", door_zone(kp, box)))
        buf_t.append(t); buf_f.append(i); buf_kp.append(kp); buf_z.append(zone["zone_id"] if zone else "")
        n += 1
        if heartbeat:
            heartbeat.frame(t)
        if n >= win and (n - win) % stride == 0:
            wins = build_windows(np.array(buf_kp, dtype=np.float32), win, win, max_gap)
            if wins:
                probs = classifier(np.stack([wins[0][1]]))
                poses = {"t": np.array(buf_t), "frame": np.array(buf_f), "zone": np.array(buf_z, dtype=object)}
                row = window_rows(name, poses, wins, probs, classifier.version)[0]
                sink.handle(tracker.tick(row["start_sec"]))
                sink.handle(tracker.feed(row))
        # 앞으로 올 구간의 시작은 지금 버퍼의 두 번째 프레임보다 늦다 → 그때까지 병합될 수 없는 이벤트는 지금 닫음
        sink.handle(tracker.tick(buf_t[1] if len(buf_t) >= 2 else buf_t[0]))


def load_windows(path, video):
    rows = []
    with open(path, newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            if r["video"] != video:
                continue
            for k in ("start_sec", "end_sec", "p_normal", "p_symptom", "p_intrusion", "p_climb"):
                r[k] = float(r[k])
            rows.append(r)
    return sorted(rows, key=lambda r: r["start_sec"])


def replay_zone(rows, cfg, override, log):
    """재생 모드 영역: windows.csv의 zone_id는 그 windows를 만든 실행의 영역(예: com5-P1-door)이라
    시연 카메라의 영역과 다를 수 있다. 카메라 설정(contracts 3.4)에 없는 영역이면
      --replay-zone이 있으면 그 값, 없으면 카메라의 세대 전용 영역이 하나일 때 그 영역으로 바꾼다."""
    ids = [z["zone_id"] for z in (cfg or {}).get("zones", [])]
    src = sorted({r["zone_id"] for r in rows if r.get("zone_id")})
    if override:
        target = override
    elif not ids or all(z in ids for z in src):
        return rows  # 카메라 설정을 모르거나 이미 맞음
    else:
        private = [z["zone_id"] for z in cfg["zones"] if z.get("type", "PRIVATE") == "PRIVATE"]
        cand = private if len(private) == 1 else (ids if len(ids) == 1 else [])
        if not cand:
            raise SystemExit(f"windows.csv 영역 {src}가 카메라 영역 {ids}에 없어요. --replay-zone으로 보낼 영역을 정해 주세요")
        target = cand[0]
    if ids and target not in ids:
        raise SystemExit(f"--replay-zone {target}이 카메라 영역 {ids}에 없어요")
    log(f"[재생] 영역 {src} → {target} (카메라 {ids or '설정 없음'})")
    for r in rows:
        if r.get("zone_id"):
            r["zone_id"] = target
    return rows


def load_frames(path, video, zone_id):
    """--replay-frames: rescore_poses.py features_frames.csv → [(t, 영역 id, 문 앞)] (영역은 재생 영역, --replay-zone 반영)"""
    stem = os.path.splitext(video)[0]
    out = []
    with open(path, newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            if os.path.splitext(r["video"])[0] != stem:
                continue
            out.append((float(r["t"]), zone_id if r.get("in_zone") == "1" else "", r.get("door_zone") == "1"))
    return sorted(out)


def run_replay(args, settings, sink, tracker_factory, clock, heartbeat, log, stop, cfg=None):
    """windows.csv 재생: 구간이 실제로 나왔을 시각(구간 끝)에 맞춰 경보에 넣는다"""
    video = args.replay_video or (os.path.basename(args.video) if args.video else None)
    if not video:
        raise SystemExit("--replay-windows에는 --replay-video(windows.csv의 video 이름)나 --video가 필요해요")
    rows = load_windows(args.replay_windows, video)
    if not rows:
        raise SystemExit(f"{args.replay_windows}에 {video} 구간이 없어요")
    rows = replay_zone(rows, cfg, args.replay_zone, log)
    version = rows[0].get("model_version", "replay")
    tracker = tracker_factory(video, version)
    win_sec = settings["window"]["size"] / settings["video"]["target_fps"]
    frames = []
    if args.replay_frames:
        zs = [r["zone_id"] for r in rows if r.get("zone_id")]
        zone_id = max(set(zs), key=zs.count) if zs else ""
        frames = load_frames(args.replay_frames, video, zone_id)
        log(f"[재생] 프레임 {len(frames)}개로 문 앞 체류 판단 (영역 {zone_id or '없음'})")
    clock.restart()
    log(f"[재생] {video} 구간 {len(rows)}개, 모델 {version}, 시작 시각 {iso(clock.base)}, 속도 x{clock.speed}")
    try:
        _replay_loop(rows, clock, stop, sink, tracker, heartbeat, win_sec, frames)
    except KeyboardInterrupt:
        log("[중지] Ctrl+C: 열린 이벤트를 닫고 남은 요청을 보낸 뒤 끝내요")
        stop.set()
    sink.handle(tracker.flush())
    log(f"[재생] 끝: 구간 {len(rows)}개")


def _replay_loop(rows, clock, stop, sink, tracker, heartbeat, win_sec, frames=()):
    fi = 0

    def presence_until(sec):  # sec까지의 프레임을 문 앞 체류에 넣는다
        nonlocal fi
        while fi < len(frames) and frames[fi][0] <= sec:
            sink.handle(tracker.feed_presence(*frames[fi]))
            fi += 1

    for r in rows:
        if stop.is_set():
            break
        # 기다리는 동안 0.5초마다: 앞으로 올 구간 시작 ≥ (지금 영상 시각 − 구간 길이)
        while clock.realtime and not stop.is_set():
            now_sec = (time.monotonic() - clock.wall0) * clock.speed
            if now_sec >= r["end_sec"]:
                break
            presence_until(now_sec)
            sink.handle(tracker.tick(now_sec - win_sec))
            if heartbeat:
                heartbeat.frame(now_sec)
            stop.wait(min(0.5, (r["end_sec"] - now_sec) / clock.speed))
        presence_until(r["end_sec"])
        sink.handle(tracker.tick(r["start_sec"]))
        sink.handle(tracker.feed(r))
    if not stop.is_set():
        presence_until(float("inf"))


def main(argv=None):
    ap = argparse.ArgumentParser(description="AI-7 AI 워커 (contracts 2·3장)")
    ap.add_argument("--backend", default=os.environ.get("BACKEND_URL", "http://localhost:8080"), help="백엔드 주소")
    ap.add_argument("--camera-id", required=True, help="백엔드에 등록된 카메라 id (예: cam-01)")
    ap.add_argument("--camera-config", default="", help="백엔드 설정을 못 읽을 때 쓸 로컬 설정 (contracts 3.4 형식)")
    ap.add_argument("--video", default="", help="실시간 모드 영상 (재생 모드에서는 클립 자르기용)")
    ap.add_argument("--replay-windows", default="", help="재생 모드: AI-6 windows.csv")
    ap.add_argument("--replay-zone", default="",
                    help="재생 모드: 보낼 영역 id (기본: windows.csv 영역이 카메라에 없으면 카메라의 세대 전용 영역 하나)")
    ap.add_argument("--replay-frames", default="",
                    help="재생 모드: rescore_poses.py features_frames.csv (alarm.caution_sec > 0일 때 문 앞 체류 판단)")
    ap.add_argument("--replay-video", default="", help="재생 모드: windows.csv의 video 이름 (기본: --video 파일 이름)")
    ap.add_argument("--settings", default=os.path.join(HERE, "settings.yaml"))
    ap.add_argument("--model", default="", help="모델 체크포인트 (settings.yaml 대신)")
    ap.add_argument("--speed", type=float, default=1.0, help="재생 속도 배수 (보내는 시각은 영상 시간 기준)")
    ap.add_argument("--fast", action="store_true", help="기다리지 않고 최대한 빨리 (테스트용)")
    ap.add_argument("--start-at", default="", help="영상 0초의 실제 시각 (ISO 8601). 기본은 지금")
    ap.add_argument("--no-clip", action="store_true", help="클립을 자르지 않음")
    ap.add_argument("--no-heartbeat", action="store_true")
    ap.add_argument("--dry-run", action="store_true", help="백엔드 없이 보낼 요청만 출력")
    ap.add_argument("--out", default=os.path.join(HERE, "runs_worker"), help="클립·전송 기록 폴더")
    ap.add_argument("--outbox", default=os.path.join(HERE, "outbox"))
    args = ap.parse_args(argv)
    if not args.video and not args.replay_windows:
        ap.error("--video(실시간) 또는 --replay-windows(재생)가 필요해요")

    import yaml
    with open(args.settings, encoding="utf-8") as f:
        settings = yaml.safe_load(f)
    os.makedirs(args.out, exist_ok=True)
    log_path = os.path.join(args.out, "worker.log")

    def log(msg):
        line = f"{datetime.now(KST).strftime('%H:%M:%S')} {msg}"
        print(line, flush=True)
        with open(log_path, "a", encoding="utf-8") as f:
            f.write(line + "\n")

    if args.dry_run:
        client = DryRunClient(log)
    else:
        client = BackendClient(args.backend, os.environ.get("WORKER_API_KEY", ""))
    start = datetime.fromisoformat(args.start_at).astimezone(KST) if args.start_at else None
    clock = Clock(start, args.speed, realtime=not args.fast)
    sender = Sender(client, args.outbox, log)
    sender.start()
    cfg_src = ConfigSource(None if args.dry_run else client, args.camera_id, args.camera_config, log)
    cfg_src.load()
    heartbeat = None
    if not args.no_heartbeat and not args.dry_run:
        heartbeat = Heartbeat(client, args.camera_id, clock, log)
        heartbeat.start()

    clipper = None
    if args.video and not args.no_clip:
        from video_io import VideoReader
        meta = VideoReader(args.video, settings["video"]["target_fps"])
        dur, width, height = meta.duration_sec, meta.width, meta.height
        meta.cap.release()
        clipper = Clipper(sender, clock, args.video, dur, width, height, os.path.join(args.out, "clips"), log)
        clipper.start()
    sink = EventSink(sender, clock, args.camera_id, clipper, log, os.path.join(args.out, "sent.jsonl"))

    def tracker_factory(video, version):
        return AlarmTracker(settings["alarm"], video, args.camera_id, version)

    stop = threading.Event()
    try:
        if args.replay_windows:
            run_replay(args, settings, sink, tracker_factory, clock, heartbeat, log, stop, cfg=cfg_src.cfg)
        else:
            run_live(args, settings, cfg_src, sink, tracker_factory, clock, heartbeat, log, stop)
    finally:
        if clipper is not None:
            clipper.finish()
        sender.drain(timeout=120)
        sender.stop()
        if heartbeat:
            heartbeat.stop_flag.set()
        left = sender.outbox_size()
        log(f"[요약] 이벤트 열림 {sink.n_open}, 상향 {sink.n_upgrade}, 닫힘 {sink.n_close}, outbox 남음 {left}"
            + (" (다음 실행 때 먼저 보내요)" if left else ""))
    return sink


if __name__ == "__main__":
    main()
