"""AI-6 5단계: 경보 규칙(AI-5 초깃값) + 이벤트 병합(D-05, contracts 2장) → events.csv 행

규칙 (settings.yaml alarm, AI-5에서 재조정)
  - 감지: 구간 확률이 임계값(th) 이상이면 그 구간은 '감지'
  - 이벤트 생성: 같은 영역에서 한 클래스가 k구간 연속 감지되면 SUSPECT 이벤트
      p_intrusion → INTRUSION_ATTEMPT, p_climb → WALL_CLIMBING (contracts 4장)
      started_at = 조건을 충족한 연속 구간의 첫 구간 시작 (contracts 3.1)
  - 병합: 이벤트가 열려 있는 동안 같은 영역에서 감지된 구간은 같은 이벤트(클래스 무관).
          마지막 감지 후 merge_gap_sec(30초) 안의 재감지도 같은 이벤트 (D-05)
  - 종료: 마지막 감지 후 merge_gap_sec 동안 재감지 없음 → ended_at = 마지막 감지 구간의 끝 (contracts 2장)
  - 최대 길이: max_event_sec(180초)를 넘으면 그 시점에 종료하고, 계속 감지되면 새 이벤트
  - 영역 밖(zone_id 없음) 구간은 판단하지 않음. 공용 영역 이벤트도 만들고 알림 여부는 백엔드가 정함 (D-04)
  - 연속 판단: 이웃 구간 시작 간격이 gap_tol_sec 이하일 때만 '연속' (사람이 안 잡혀 구간이 빠지면 끊김)
  - 체류 규칙(선택, dwell_sec > 0): k구간 연속 대신 '최근 dwell_sec초 동안의 구간 중 dwell_frac 이상이 감지'이고
    지금 구간도 감지일 때 이벤트를 연다. 문 앞에 잠깐 서는 정상 귀가(수 초)와 오래 머무는 침입 시도(수십 초)를
    체류 시간으로 가른다 (AI-17 분석: 모델이 '정지 = 침입'에 가깝게 반응). started_at = 그 기간 첫 감지 구간의 시작.
    기간은 구간 끝 시각 기준이라 실제로 보는 영상은 dwell_sec + 구간 길이(48프레임 = 3.2초), 14초면 약 17초.
    사람이 dwell_reset_sec(기본 2초, #89 손목 초기화와 같은 값) 넘게 안 잡히면 다른 방문으로 보고 기록을 비운다.
    안 잡힌 시간 = 이웃 구간 시작 간격 - 평소 구간 간격(stride, 지금까지 본 가장 작은 간격).

  - 주의(선택, caution_sec > 0, AI-16): 실시간 워커가 프레임마다 feed_presence로 '문 앞'(발 위치가 도어락에서
    몸통 × door_k 안) 여부를 넣는다. 문 앞 체류가 caution_sec를 넘으면 CAUTION·LOITERING 이벤트를 연다
    (caution_bridge_sec 이하 끊김은 이어진 것으로, started_at = 체류 시작). 열려 있는 CAUTION은 문 앞에 있는 동안 이어지고
    마지막 문 앞 시각 + merge_gap_sec이 지나면 닫힌다. 그 사이 위 SUSPECT 조건을 채우면 새 이벤트를 열지 않고
    같은 이벤트를 SUSPECT로 올린다("upgrade", 워커는 PATCH level·action, contracts 3.2). SUSPECT가 먼저 열려 있으면
    CAUTION은 따로 열지 않는다. detect_events(배치)는 프레임을 받지 않아 CAUTION을 만들지 않는다.

Must 단계는 SUSPECT만 만든다 (CAUTION·등급 상향은 Should, caution_sec 기본 0).
alert_sec: 실시간이었다면 POST가 나갔을 시각 = 조건을 채운 k번째 구간의 끝
           (체류 규칙이면 조건을 채운 구간의 끝). 탐지 지연 계산용.

구현: AlarmTracker가 구간을 하나씩 받아 이벤트를 열고 닫는다(AI-7 워커가 실시간으로 씀).
detect_events는 영상 하나의 구간을 한꺼번에 넣는 래퍼라 AI-6·AI-5·AI-8 결과는 이전과 같다.
"""
import uuid
from collections import deque

CLASS_ACTION = [("p_intrusion", "INTRUSION_ATTEMPT"), ("p_climb", "WALL_CLIMBING")]
EVENT_FIELDS = ["video", "event_id", "zone_id", "level", "action", "start_sec", "end_sec", "max_prob",
                "alert_sec", "n_windows", "camera_id", "model_version"]


def new_event(video, zone, action, key, start, end, prob, n, camera_id, model_version, level="SUSPECT"):
    return {"video": video, "event_id": str(uuid.uuid4()), "zone_id": zone, "level": level, "action": action,
            "start_sec": start, "end_sec": end, "max_prob": prob, "alert_sec": end, "n_windows": n,
            "camera_id": camera_id, "model_version": model_version, "_last_hit": end, "_key": key}


def public(ev):
    """밖으로 내보내는 이벤트 사본 (내부 키 제거, 확률 반올림)"""
    out = {k: v for k, v in ev.items() if not k.startswith("_")}
    out["max_prob"] = round(float(out["max_prob"]), 4)
    return out


class AlarmTracker:
    """구간 행을 시간순으로 받아 이벤트를 열고 닫는다.

    feed(row)·feed_presence(t, zone, in_door)·tick(t)·flush()는 [("open" | "upgrade" | "close", 이벤트 사본)] 목록을 돌려준다.
      - open: 조건을 처음 채운 순간 (워커는 이때 POST)
      - upgrade: 열려 있는 CAUTION이 SUSPECT 조건을 채운 순간 (워커는 같은 event_id로 PATCH level·action)
      - close: 종료가 확정된 순간 (워커는 이때 PATCH ended_at·confidence, 클립 업로드)
    같은 이벤트의 open은 항상 close보다 먼저 나온다.
    """

    def __init__(self, cfg, video, camera_id, model_version):
        self.th, self.k = cfg["th"], cfg["k"]
        self.gap, self.max_len, self.tol = cfg["merge_gap_sec"], cfg["max_event_sec"], cfg["gap_tol_sec"]
        self.video, self.camera_id, self.model_version = video, camera_id, model_version
        self.dwell, self.dwell_frac = float(cfg.get("dwell_sec") or 0), float(cfg.get("dwell_frac", 0.5))
        self.dwell_reset = float(cfg.get("dwell_reset_sec", 2.0))
        self.caution = float(cfg.get("caution_sec") or 0)
        self.caution_bridge = float(cfg.get("caution_bridge_sec", 2.0))
        # zone_id → {"runs": {key: (길이, 첫 구간 시작, 최대 확률)}, "prev_start": 시각, "ev": 열린 이벤트 또는 None}
        self.state = {}

    def _zone(self, z):
        # door: [문 앞 체류 시작, 마지막 문 앞 시각], probs: (구간 끝, p_intrusion) — CAUTION 신뢰도용
        return self.state.setdefault(z, {"runs": {}, "prev_start": None, "ev": None, "recent": deque(),
                                         "door": [None, None], "probs": deque()})

    def _close(self, st, out):
        ev = st["ev"]
        if ev is not None:
            out.append(("close", public(ev)))
            st["ev"] = None

    def _open(self, st, ev, out):
        st["ev"] = ev
        out.append(("open", public(ev)))

    def feed(self, r):
        """r: windows.csv 행 하나(dict, 확률은 float). 이전 행보다 start_sec가 작으면 안 된다"""
        out = []
        z = r["zone_id"]
        if not z:
            return out
        st = self._zone(z)
        t0, t1 = r["start_sec"], r["end_sec"]
        contiguous = st["prev_start"] is not None and t0 - st["prev_start"] <= self.tol
        st["prev_start"] = t0
        hits = {key: r[key] >= self.th for key, _ in CLASS_ACTION}

        # 열린 이벤트: 30초 넘게 재감지가 없었으면 종료
        ev = st["ev"]
        if ev is not None and t0 - ev["_last_hit"] > self.gap:
            self._close(st, out)
            ev = None

        # 체류 규칙용: 최근 dwell_sec초 구간 (끝 시각, 시작 시각, 클래스별 감지, 확률)
        if self.dwell > 0:
            rec = st["recent"]
            if rec:
                gap = t0 - rec[-1][1]
                if 0 < gap <= self.dwell_reset:  # 평소 구간 간격(stride) 추정. 공백 자체는 stride 로 쓰지 않음
                    st["step"] = min(st.get("step") or gap, gap)
                if gap - (st.get("step") or 0.0) > self.dwell_reset:  # 실제로 안 잡힌 시간 → 다른 방문으로 보고 다시 지켜봄
                    rec.clear()
            rec.append((t1, t0, hits, {key: r[key] for key, _ in CLASS_ACTION}))
            while rec and rec[0][0] < t1 - self.dwell:
                rec.popleft()

        if self.caution > 0:
            st["probs"].append((t1, r["p_intrusion"]))
            while st["probs"] and st["probs"][0][0] < t1 - self.max_len:
                st["probs"].popleft()

        # 클래스별 연속 감지 길이
        for key, _ in CLASS_ACTION:
            n, first, mx = st["runs"].get(key, (0, None, 0.0))
            if hits[key]:
                st["runs"][key] = (n + 1, first, max(mx, r[key])) if (contiguous and n > 0) else (1, t0, r[key])
            else:
                st["runs"][key] = (0, None, 0.0)

        if ev is not None and ev["level"] == "CAUTION":
            # 열린 CAUTION: SUSPECT 조건을 채우면 같은 이벤트를 올린다. 못 채우면 구간은 병합하지 않음(문 앞 체류로만 이어짐)
            ev["max_prob"] = max(ev["max_prob"], r["p_intrusion"])
            cond = self._ready(st, r, hits)
            if cond is not None:
                key, act, _start, prob, n = cond
                ev.update(level="SUSPECT", action=act, _key=key, max_prob=max(ev["max_prob"], prob),
                          n_windows=ev["n_windows"] + n, end_sec=max(ev["end_sec"], t1),
                          _last_hit=max(ev["_last_hit"], t1))
                out.append(("upgrade", public(ev)))
            return out

        if ev is not None:
            if any(hits.values()):
                if t1 - ev["start_sec"] > self.max_len:  # 최대 길이 초과 → 끊고 이 구간부터 새 이벤트 (계속 감지 중)
                    key, act = ev["_key"], ev["action"]
                    self._close(st, out)
                    self._open(st, new_event(self.video, z, act, key, t0, t1, r[key], 1, self.camera_id,
                                             self.model_version), out)
                    return out
                ev["end_sec"] = t1
                ev["_last_hit"] = t1
                ev["n_windows"] += 1
                ev["max_prob"] = max(ev["max_prob"], r[ev["_key"]])
            return out

        cond = self._ready(st, r, hits)
        if cond is not None:
            key, act, first, mx, n = cond
            self._open(st, new_event(self.video, z, act, key, first, t1, mx, n, self.camera_id, self.model_version),
                       out)
        return out

    def _ready(self, st, r, hits):
        """SUSPECT 조건을 채웠으면 (클래스 키, action, started 초, 최대 확률, 구간 수), 아니면 None"""
        if self.dwell > 0:
            return self._ready_dwell(st, r, hits)
        # k구간 연속 (먼저 채운 클래스, 같이 채우면 확률 높은 쪽)
        ready = [(r[key], key, act) for key, act in CLASS_ACTION if st["runs"][key][0] >= self.k]
        if not ready:
            return None
        _, key, act = max(ready)
        n, first, mx = st["runs"][key]
        return key, act, first, mx, n

    def _ready_dwell(self, st, r, hits):
        """체류 규칙 (열린 SUSPECT 이벤트가 없을 때만 불림)"""
        rec = st["recent"]
        if len(rec) < 2 or rec[-1][0] - rec[0][0] < 0.9 * self.dwell:
            return None  # 아직 dwell_sec만큼 지켜보지 못함
        ready = []
        for key, act in CLASS_ACTION:
            hit_rows = [x for x in rec if x[2][key]]
            if hits[key] and len(hit_rows) / len(rec) >= self.dwell_frac:
                ready.append((r[key], key, act, hit_rows))
        if not ready:
            return None
        _, key, act, hit_rows = max(ready, key=lambda x: x[0])
        return key, act, hit_rows[0][1], max(x[3][key] for x in hit_rows), len(hit_rows)

    def feed_presence(self, t, z, in_door):
        """실시간 프레임 하나: t(영상 초), z(사람이 들어간 영역 id, 없으면 ""), in_door(발 위치가 문 앞인지).
        caution_sec가 0이면 아무것도 하지 않는다. 시간순으로, feed와 섞어서 부른다"""
        out = []
        if self.caution <= 0 or not z:
            return out
        st = self._zone(z)
        ev = st["ev"]
        if ev is not None and t - ev["_last_hit"] > self.gap:
            self._close(st, out)
            ev = None
        if not in_door:
            return out
        d = st["door"]
        if d[1] is None or t - d[1] > self.caution_bridge:
            d[0] = t  # 새 체류
        d[1] = t
        if ev is not None:
            if ev["level"] == "CAUTION":
                if t - ev["start_sec"] > self.max_len:  # 최대 길이: 닫고 체류를 다시 센다
                    self._close(st, out)
                    d[0] = t
                else:
                    ev["end_sec"] = ev["_last_hit"] = t
            return out  # SUSPECT가 열려 있으면 CAUTION은 따로 열지 않음
        if t - d[0] >= self.caution:
            prob = max((p for e, p in st["probs"] if e >= d[0]), default=0.0)
            self._open(st, new_event(self.video, z, "LOITERING", None, d[0], t, prob, 0, self.camera_id,
                                     self.model_version, level="CAUTION"), out)
        return out

    def tick(self, earliest_next_start):
        """실시간용: 앞으로 들어올 구간의 start_sec가 earliest_next_start 이상임이 확실할 때 부른다.
        그 구간이 와도 병합될 수 없는 이벤트(마지막 감지 + 30초 < earliest_next_start)를 지금 닫는다.
        feed만 쓸 때와 ended_at·병합 결과가 같고, 닫는 시점만 앞당겨진다(사람이 사라져 구간이 안 들어와도 종료)."""
        out = []
        for st in self.state.values():
            ev = st["ev"]
            if ev is not None and earliest_next_start - ev["_last_hit"] > self.gap:
                self._close(st, out)
        return out

    def flush(self):
        """영상이 끝남: 열린 이벤트를 모두 닫는다"""
        out = []
        for st in self.state.values():
            self._close(st, out)
        return out


def detect_events(rows, cfg, video, camera_id, model_version):
    """rows: 한 영상의 windows.csv 행(dict, 확률은 float) → events 행 목록 (start_sec 순)"""
    tracker = AlarmTracker(cfg, video, camera_id, model_version)
    closed = []
    for r in sorted(rows, key=lambda r: r["start_sec"]):
        closed += [ev for kind, ev in tracker.feed(r) if kind == "close"]
    closed += [ev for kind, ev in tracker.flush() if kind == "close"]
    return sorted(closed, key=lambda e: e["start_sec"])
