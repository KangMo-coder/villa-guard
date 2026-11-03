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

Must 단계는 SUSPECT만 만든다 (CAUTION·등급 상향은 Should, BE-4 후속 PR 이후).
alert_sec: 실시간이었다면 POST가 나갔을 시각 = 조건을 채운 k번째 구간의 끝. 탐지 지연 계산용.
"""
import uuid

CLASS_ACTION = [("p_intrusion", "INTRUSION_ATTEMPT"), ("p_climb", "WALL_CLIMBING")]
EVENT_FIELDS = ["video", "event_id", "zone_id", "level", "action", "start_sec", "end_sec", "max_prob",
                "alert_sec", "n_windows", "camera_id", "model_version"]


def new_event(video, zone, action, key, start, end, prob, n, camera_id, model_version):
    return {"video": video, "event_id": str(uuid.uuid4()), "zone_id": zone, "level": "SUSPECT", "action": action,
            "start_sec": start, "end_sec": end, "max_prob": prob, "alert_sec": end, "n_windows": n,
            "camera_id": camera_id, "model_version": model_version, "_last_hit": end, "_key": key}


def detect_events(rows, cfg, video, camera_id, model_version):
    """rows: 한 영상의 windows.csv 행(dict, 확률은 float). 시간순 정렬 가정 → events 행 목록"""
    th, k = cfg["th"], cfg["k"]
    gap, max_len, tol = cfg["merge_gap_sec"], cfg["max_event_sec"], cfg["gap_tol_sec"]
    rows = sorted(rows, key=lambda r: r["start_sec"])
    events = []
    state = {}  # zone_id → {"runs": {key: (길이, 첫 구간 시작, 최대 확률)}, "prev_start": 시각, "ev": 열린 이벤트 또는 None}

    def close(st):
        ev = st["ev"]
        if ev is not None:
            events.append(ev)
            st["ev"] = None

    for r in rows:
        z = r["zone_id"]
        if not z:
            continue
        st = state.setdefault(z, {"runs": {}, "prev_start": None, "ev": None})
        t0, t1 = r["start_sec"], r["end_sec"]
        contiguous = st["prev_start"] is not None and t0 - st["prev_start"] <= tol
        st["prev_start"] = t0
        hits = {key: r[key] >= th for key, _ in CLASS_ACTION}

        # 열린 이벤트: 30초 넘게 재감지가 없었으면 종료
        ev = st["ev"]
        if ev is not None and t0 - ev["_last_hit"] > gap:
            close(st)
            ev = None

        # 클래스별 연속 감지 길이
        for key, _ in CLASS_ACTION:
            n, first, mx = st["runs"].get(key, (0, None, 0.0))
            if hits[key]:
                st["runs"][key] = (n + 1, first, max(mx, r[key])) if (contiguous and n > 0) else (1, t0, r[key])
            else:
                st["runs"][key] = (0, None, 0.0)

        if ev is not None:
            if any(hits.values()):
                if t1 - ev["start_sec"] > max_len:  # 최대 길이 초과 → 끊고 이 구간부터 새 이벤트 (계속 감지 중)
                    key, act = ev["_key"], ev["action"]
                    close(st)
                    st["ev"] = new_event(video, z, act, key, t0, t1, r[key], 1, camera_id, model_version)
                    continue
                else:
                    ev["end_sec"] = t1
                    ev["_last_hit"] = t1
                    ev["n_windows"] += 1
                    ev["max_prob"] = max(ev["max_prob"], r[ev["_key"]])
            if ev is not None:
                continue

        # 새 이벤트: k구간 연속 (먼저 채운 클래스, 같이 채우면 확률 높은 쪽)
        ready = [(r[key], key, act) for key, act in CLASS_ACTION if st["runs"][key][0] >= k]
        if ready:
            _, key, act = max(ready)
            n, first, mx = st["runs"][key]
            st["ev"] = new_event(video, z, act, key, first, t1, mx, n, camera_id, model_version)
    for st in state.values():
        close(st)
    out = []
    for ev in sorted(events, key=lambda e: e["start_sec"]):
        ev = {k_: v for k_, v in ev.items() if not k_.startswith("_")}
        ev["max_prob"] = round(float(ev["max_prob"]), 4)
        out.append(ev)
    return out
