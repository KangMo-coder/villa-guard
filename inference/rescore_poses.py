"""저장된 poses로 3~5단계만 다시 실행 (YOLO 없이): 도어락 좌표 교체 → 구간·GRU → 경보 규칙 → windows/events
+ 손·도어락 특징(D-17 결정 7~10, AI-16 서성거림 baseline 입력)

AI-6 pipeline.py가 남긴 poses/<영상>.npz(15fps 관절 16점, 16번째 = 도어락, 픽셀 좌표)를 읽어서
  1. --door-points가 있으면 영상마다 도어락 점(16번째)을 그 좌표로 바꾼다 (원래 도어락이 있던 프레임만, 기본)
  2. pipeline과 같은 함수(classifier.build_windows, window_rows, alarm.detect_events)로 windows.csv·events.csv
  3. 손목–도어락 거리, 반경 r 안 시간·횟수, 문 영역 체류 시간 → features_*.csv
지표는 결과를 eval_ai8.py에 그대로 넣어 계산한다 (light.csv는 원래 실행의 것을 씀: 영상이 같으므로).

사용법 (레포 루트에서)
  # 설정: 원래 실행과 같은 결과를 내려면 그 실행의 run.json에 남은 settings로 만든 yaml을 --settings로 준다
  #   (지금 settings.yaml이 그 뒤에 바뀌었을 수 있으므로. device는 cpu로 바꿔도 결과가 같음)
  python -c "import json,yaml; s=json.load(open('<ai6_com5_v2>/run.json'))['settings']; \
s['detector']['device']='cpu'; yaml.safe_dump(s, open('settings_v2.yaml','w'), allow_unicode=True)"
  # 0) 재현 확인: 좌표를 안 바꾸면 원래 windows/events와 같아야 함
  python inference/rescore_poses.py --poses <ai6_com5_v2>/poses --run-json <ai6_com5_v2>/run.json \
      --settings settings_v2.yaml --model final_unified_seed0.pt --out runs_ai8/v2_rescore
  # 1) v3: 클립별 도어락 좌표 (door_points.csv: video, door_x, door_y 0~1, [note])
  python inference/rescore_poses.py --poses ... --run-json ... --model ... --door-points door_points.csv --out runs_ai8/v3
  # 특징만 (GRU 없이, torch 필요 없음)
  python inference/rescore_poses.py --poses ... --run-json ... --door-points door_points.csv --no-model --out ...

도어락 교체 범위 (--door-frames)
  keep (기본): 원래 도어락이 있던 프레임만 새 좌표로 → v2와 차이가 '좌표'뿐이게
  all        : 모든 프레임에 새 좌표 (학습 데이터처럼 매 프레임 도어락)
  --door-points에 없는 영상은 원래 좌표 그대로 두고 rescore.json의 door_source에 'original'로 남긴다.

손·도어락 특징 (도어락 좌표는 위에서 정한 것, 몸통 길이 단위)
  - 몸통 길이: 목–골반 거리. 프레임마다 흔들리므로 최근 --torso-sec초(기본 1초)의 관측값 중앙값 (실시간처럼 과거만 사용)
  - 손목 거리: 두 손목 중 도어락에 가까운 쪽 거리 ÷ 몸통 길이 (손목이 둘 다 결측이면 빈 값)
  - 근접(near): 거리 < r이면 새 접근, > r × --hand-exit이면 나감 (떨림이 여러 번으로 세어지지 않게)
      · 손목이 안 보이는 프레임은 결측(near 빈 값)이고 근접 시간에 넣지 않는다
      · 횟수는 r × hand-exit 밖으로 나간 게 관측돼야 다음 접근을 새로 센다 (잠깐 가려졌다 다시 보이면 같은 접근)
      · 손목 결측이 --hand-reset-sec초(2초)를 넘거나 사람이 --dwell-gap초(1초)를 넘게 안 보이면(추적 끊김)
        상태를 초기화한다 → 나갔다가 다시 와서 손을 대면 새 접근
  - 감시영역 체류(zone_*): poses의 zone(발 위치가 감시영역 안). 끊김이 --dwell-gap초 이하면 이어진 것으로 봄
      ※ 감시영역이 화면 전체인 실행(COM-5 등)에서는 '화면에 보인 시간'이라 체류 규칙 근거로 쓰지 않는다
  - 도어락 기준 체류(door_*): 발 위치(박스 아래쪽 가운데)가 도어락에서 몸통 길이 × --door-k 안인 시간.
      감시영역 설정과 무관해서 COM-5에서도 문 앞 체류로 쓸 수 있다
  출력
    features_frames.csv : 프레임별 video, t, present, in_zone, torso_px, wrist_dist, near(1/0/빈 값), near_entry,
                          foot_dist, door_zone
    features_videos.csv : 영상별 체류(감시영역·도어락 기준, 전체·최장 연속), 근접 시간·횟수, 최소 거리,
                          손목 관측 비율, note(moving 등)
    features_events.csv : 이벤트별 같은 값 (이벤트 구간 [start_sec, end_sec] 안)
  r·k를 바꿔 보려면 다시 돌리지 말고 features_frames.csv의 wrist_dist·foot_dist로 계산하면 된다.
"""
import argparse
import csv
import glob
import json
import os
import sys

import numpy as np
import yaml

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

NECK, MIDHIP, RWRIST, LWRIST, DOORLOCK = 1, 8, 4, 7, 15
FRAME_FIELDS = ["video", "t", "present", "in_zone", "torso_px", "wrist_dist", "near", "near_entry",
                "foot_dist", "door_zone"]
SUMMARY_FIELDS = ["zone_sec", "zone_max_sec", "door_sec", "door_max_sec", "near_sec", "near_count",
                  "wrist_dist_min", "wrist_seen"]


# ───────────────────────── 입력 ─────────────────────────

def read_door_points(path):
    """door_points.csv → {영상 이름: (x, y, note)}. x·y는 0~1. 뒤에 붙은 확인용 열은 무시"""
    out = {}
    with open(path, newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            v = (r.get("video") or "").strip()
            x, y = (r.get("door_x") or "").strip(), (r.get("door_y") or "").strip()
            if not v:
                continue
            if not x or not y:
                out[v] = (None, None, (r.get("note") or "").strip())  # 안 보이는 클립 → 결측
                continue
            x, y = float(x), float(y)
            if not (0 <= x <= 1 and 0 <= y <= 1):
                raise SystemExit(f"{path} {v}: door_x·door_y는 0~1이어야 해요 ({x}, {y})")
            out[v] = (x, y, (r.get("note") or "").strip())
    return out


def match_door(video, points):
    """poses 이름(확장자 없음)과 door_points의 video(확장자 있을 수 있음)를 맞춤"""
    if video in points:
        return points[video]
    stem = os.path.splitext(video)[0]
    for k, v in points.items():
        if os.path.splitext(k)[0] == stem:
            return v
    return None


def replace_door(kp, door_px, mode):
    """kp (T,16,2) 사본에서 도어락 점 교체. door_px None → 결측. → (새 kp, 바뀐 프레임 수)"""
    kp = kp.copy()
    had = ~np.isnan(kp[:, DOORLOCK, 0])
    target = np.ones(len(kp), bool) if mode == "all" else had
    kp[target, DOORLOCK] = np.nan if door_px is None else door_px
    return kp, int(target.sum())


# ───────────────────────── 특징 ─────────────────────────

def torso_lengths(kp, win):
    """프레임별 몸통 길이(목–골반): 최근 win프레임 관측값의 중앙값. 관측이 없으면 NaN"""
    raw = np.linalg.norm(kp[:, NECK] - kp[:, MIDHIP], axis=1)  # 둘 중 하나라도 NaN이면 NaN
    out = np.full(len(kp), np.nan)
    for i in range(len(kp)):
        w = raw[max(0, i - win + 1):i + 1]
        w = w[~np.isnan(w) & (w > 1)]
        if len(w):
            out[i] = np.median(w)
    return out


def wrist_distance(kp, torso):
    """두 손목 중 도어락에 가까운 쪽 거리 ÷ 몸통 길이"""
    d = np.stack([np.linalg.norm(kp[:, j] - kp[:, DOORLOCK], axis=1) for j in (RWRIST, LWRIST)], 1)
    with np.errstate(invalid="ignore"):
        dmin = np.where(np.isnan(d).all(1), np.nan, np.nanmin(np.where(np.isnan(d), np.inf, d), 1))
        return dmin / torso


def present_mask(kp):
    """사람이 보이는 프레임 (도어락 빼고 관절 15점 중 하나라도 관측)"""
    return ~np.isnan(kp[:, :DOORLOCK, 0]).all(1)


def foot_distance(box, kp, torso):
    """발 위치(사람 박스 아래쪽 가운데 = 감시영역 판정과 같은 점)와 도어락 거리 ÷ 몸통 길이. 사람이 없으면 NaN"""
    foot = np.stack([(box[:, 0] + box[:, 2]) / 2, box[:, 3]], 1)
    return np.linalg.norm(foot - kp[:, DOORLOCK], axis=1) / torso


def near_state(dist, present, r, exit_ratio, reset_frames, lost_frames):
    """손목 근접 → (near, entry)
    near : 1 근접 / 0 아님 / -1 손목 결측 (결측 프레임은 근접 시간에 넣지 않음)
    entry: 새 접근이 시작된 프레임에 1
    - 히스테리시스: 상태 0에서 거리 < r이면 새 접근, 상태 1에서 거리 > r × exit_ratio이면 나감
    - 손목이 잠깐 안 보여도 상태는 기억한다. 다시 보였을 때 아직 가까우면 같은 접근 (가림 때문에 횟수가 늘지 않게)
    - 손목 결측이 reset_frames를 넘게 이어지거나, 사람이 lost_frames를 넘게 안 보이면(추적 끊김) 상태를 0으로
      → 나갔다가 다시 와서 손을 대면 새 접근으로 센다"""
    near = np.full(len(dist), -1, np.int8)
    entry = np.zeros(len(dist), np.int8)
    state = miss = absent = 0
    for i, d in enumerate(dist):
        absent = 0 if present[i] else absent + 1
        if np.isnan(d):
            miss += 1
            if miss > reset_frames or absent > lost_frames:
                state = 0
            continue
        miss = 0
        if state == 0 and d < r:
            state, entry[i] = 1, 1
        elif state == 1 and d > r * exit_ratio:
            state = 0
        near[i] = state
    return near, entry


def dwell_runs(in_zone, t, gap):
    """영역 안 프레임을 이어서(끊김 ≤ gap초) → (전체 체류 초, 최장 연속 체류 초)"""
    idx = np.flatnonzero(in_zone)
    if len(idx) == 0:
        return 0.0, 0.0
    dt = float(np.median(np.diff(t))) if len(t) > 1 else 0.0
    runs, s, p = [], idx[0], idx[0]
    for i in idx[1:]:
        if t[i] - t[p] > gap + 1e-6:
            runs.append((s, p)); s = i
        p = i
    runs.append((s, p))
    lens = [t[e] - t[s] + dt for s, e in runs]
    return float(sum(lens)), float(max(lens))


def summarize(t, f, dwell_gap, sel=None):
    """sel(불리언) 범위의 특징 요약 (영상 전체 또는 이벤트 구간). f = features()의 결과"""
    if sel is None:
        sel = np.ones(len(t), bool)
    t = t[sel]
    if len(t) == 0:
        return {k: "" for k in SUMMARY_FIELDS}
    g = {k: v[sel] for k, v in f.items()}
    dt = float(np.median(np.diff(t))) if len(t) > 1 else 0.0
    z_total, z_max = dwell_runs(g["in_zone"], t, dwell_gap)
    d_total, d_max = dwell_runs(g["door_zone"], t, dwell_gap)
    seen = ~np.isnan(g["wrist_dist"])
    return {"zone_sec": round(z_total, 2), "zone_max_sec": round(z_max, 2),
            "door_sec": round(d_total, 2), "door_max_sec": round(d_max, 2),
            "near_sec": round(float((g["near"] == 1).sum()) * dt, 2), "near_count": int(g["entry"].sum()),
            "wrist_dist_min": round(float(np.nanmin(g["wrist_dist"])), 3) if seen.any() else "",
            "wrist_seen": round(float(seen.mean()), 3)}


def features(kp, box, t, zone, args):
    """프레임별 특징 dict (모두 길이 T)"""
    fps = 1.0 / float(np.median(np.diff(t))) if len(t) > 1 else 15.0
    torso = torso_lengths(kp, max(1, int(round(args.torso_sec * fps))))
    present = present_mask(kp)
    dist = wrist_distance(kp, torso)
    near, entry = near_state(dist, present, args.hand_r, args.hand_exit,
                             int(round(args.hand_reset_sec * fps)), int(round(args.dwell_gap * fps)))
    foot = foot_distance(box, kp, torso)
    with np.errstate(invalid="ignore"):
        door_zone = foot < args.door_k  # NaN(사람·도어락·몸통 없음)은 False
    return {"present": present, "in_zone": np.array([bool(z) for z in zone]), "torso": torso,
            "wrist_dist": dist, "near": near, "entry": entry, "foot_dist": foot, "door_zone": door_zone}


# ───────────────────────── main ─────────────────────────

def write_rows(path, rows, fields, mode="a"):
    new = mode == "w" or not os.path.exists(path)
    with open(path, mode, newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fields, extrasaction="ignore")
        if new:
            w.writeheader()
        w.writerows(rows)


def main():
    ap = argparse.ArgumentParser(description="저장된 poses로 GRU·경보 규칙만 다시 실행 + 손·도어락 특징")
    ap.add_argument("--poses", required=True, help="pipeline 출력의 poses 폴더")
    ap.add_argument("--run-json", required=True, help="같은 실행의 run.json (영상 해상도·camera_id)")
    ap.add_argument("--out", required=True)
    ap.add_argument("--settings", default=os.path.join(HERE, "settings.yaml"))
    ap.add_argument("--model", default="", help="모델 체크포인트 (없으면 settings.yaml model.checkpoint)")
    ap.add_argument("--no-model", action="store_true", help="GRU·경보 없이 특징만")
    ap.add_argument("--door-points", default="", help="video, door_x, door_y (0~1) CSV. 없으면 원래 도어락 그대로")
    ap.add_argument("--door-frames", choices=["keep", "all"], default="keep")
    ap.add_argument("--hand-r", type=float, default=0.5, help="근접 반경 (몸통 길이 단위)")
    ap.add_argument("--hand-exit", type=float, default=1.5, help="근접에서 나오는 거리 = r × 이 값")
    ap.add_argument("--hand-reset-sec", type=float, default=2.0,
                    help="손목 결측이 이 초를 넘게 이어지면 근접 상태 초기화 (다시 오면 새 접근)")
    ap.add_argument("--door-k", type=float, default=3.0,
                    help="도어락 기준 체류: 발 위치가 도어락에서 몸통 길이 × 이 값 안이면 문 앞")
    ap.add_argument("--torso-sec", type=float, default=1.0)
    ap.add_argument("--dwell-gap", type=float, default=1.0,
                    help="체류에서 이 초 이하 끊김은 이어진 것으로. 사람이 이보다 오래 안 보이면 추적 끊김(근접 상태 초기화)")
    ap.add_argument("--limit", type=int, default=0)
    args = ap.parse_args()

    settings = yaml.safe_load(open(args.settings, encoding="utf-8"))
    with open(args.run_json, encoding="utf-8") as f:
        run = {v["video"]: v for v in json.load(f)["videos"] if "error" not in v}
    files = sorted(glob.glob(os.path.join(args.poses, "*.npz")))[: args.limit or None]
    if not files:
        raise SystemExit(f"poses가 없어요: {args.poses}")
    points = read_door_points(args.door_points) if args.door_points else {}
    os.makedirs(args.out, exist_ok=True)
    outs = ["windows.csv", "events.csv", "features_frames.csv", "features_videos.csv", "features_events.csv"]
    for fn in outs:
        if os.path.exists(os.path.join(args.out, fn)):
            os.remove(os.path.join(args.out, fn))

    classifier = None
    if not args.no_model:
        from classifier import Classifier
        mcfg = dict(settings["model"])
        if args.model:
            mcfg["checkpoint"] = args.model
        if not os.path.exists(mcfg["checkpoint"]):
            raise SystemExit(f"모델 파일이 없어요: {mcfg['checkpoint']}  (--model로 지정하거나 --no-model)")
        classifier = Classifier(mcfg, settings["detector"]["device"])
        print(f"분류 모델: {mcfg['checkpoint']} ({classifier.version}, {classifier.device})")

    info, missing = [], []
    for k, path in enumerate(files, 1):
        stem = os.path.splitext(os.path.basename(path))[0]
        rv = run.get(stem + ".mp4") or next((v for n, v in run.items() if os.path.splitext(n)[0] == stem), None)
        if rv is None:
            missing.append(stem)
            continue
        name, (w, h) = rv["video"], rv["size"]
        p = np.load(path, allow_pickle=False)
        kp, t, fr, zone = p["kp"].astype(np.float32), p["t"], p["frame"], p["zone"]
        src, note, n_changed = "original", "", 0
        if args.door_points:
            m = match_door(name, points)
            if m is not None:
                x, y, note = m
                door_px = None if x is None else (x * w, y * h)
                kp, n_changed = replace_door(kp, door_px, args.door_frames)
                src = "door_points" if x is not None else "door_points (결측)"
        n_win = n_ev = 0
        events = []
        if classifier is not None:
            from alarm import EVENT_FIELDS, detect_events
            from classifier import WINDOW_FIELDS, build_windows, window_rows
            ws = settings["window"]
            wins = build_windows(kp, ws["size"], ws["stride"], ws["max_gap"])
            probs = classifier(np.stack([x for _, x in wins]) if wins else np.zeros((0,)))
            wrows = window_rows(name, {"t": t, "frame": fr, "zone": zone}, wins, probs, classifier.version)
            write_rows(os.path.join(args.out, "windows.csv"), wrows, WINDOW_FIELDS)
            events = detect_events(wrows, settings["alarm"], name, rv.get("camera_id", ""), classifier.version)
            write_rows(os.path.join(args.out, "events.csv"), events, EVENT_FIELDS)
            n_win, n_ev = len(wins), len(events)
        f = features(kp, p["box"].astype(np.float32), t, zone, args)
        num = lambda x, nd: "" if np.isnan(x) else round(float(x), nd)
        frows = [{"video": name, "t": round(float(t[i]), 3), "present": int(f["present"][i]),
                  "in_zone": int(f["in_zone"][i]), "torso_px": num(f["torso"][i], 1),
                  "wrist_dist": num(f["wrist_dist"][i], 3), "near": "" if f["near"][i] < 0 else int(f["near"][i]),
                  "near_entry": int(f["entry"][i]), "foot_dist": num(f["foot_dist"][i], 3),
                  "door_zone": int(f["door_zone"][i])} for i in range(len(t))]
        write_rows(os.path.join(args.out, "features_frames.csv"), frows, FRAME_FIELDS)
        vrow = {"video": name, "note": note, "door_source": src,
                **summarize(t, f, args.dwell_gap), "events": n_ev}
        write_rows(os.path.join(args.out, "features_videos.csv"), [vrow],
                   ["video", "note", "door_source"] + SUMMARY_FIELDS + ["events"])
        erows = []
        for ev in events:
            sel = (t >= float(ev["start_sec"])) & (t <= float(ev["end_sec"]))
            erows.append({"video": name, "event_id": ev["event_id"], "action": ev["action"],
                          "start_sec": ev["start_sec"], "end_sec": ev["end_sec"], "note": note,
                          **summarize(t, f, args.dwell_gap, sel)})
        if erows:
            write_rows(os.path.join(args.out, "features_events.csv"), erows,
                       ["video", "event_id", "action", "start_sec", "end_sec", "note"] + SUMMARY_FIELDS)
        info.append({"video": name, "door_source": src, "note": note, "door_frames_changed": n_changed,
                     "frames": int(len(t)), "windows": n_win, "events": n_ev})
        print(f"[{k}/{len(files)}] {name}: 도어락 {src}{' (' + note + ')' if note else ''} {n_changed}프레임 | "
              f"구간 {n_win} 이벤트 {n_ev}", flush=True)

    unused = sorted(set(points) - {i["video"] for i in info} - {os.path.splitext(i["video"])[0] for i in info})
    with open(os.path.join(args.out, "rescore.json"), "w", encoding="utf-8") as f:
        json.dump({"args": vars(args), "settings": settings, "videos": info, "poses_without_run_json": missing,
                   "door_points_unused": unused}, f, ensure_ascii=False, indent=2)
    print(f"완료: {os.path.abspath(args.out)} | 영상 {len(info)}개"
          + (f" | run.json에 없는 poses {len(missing)}개" if missing else "")
          + (f" | door_points에서 안 쓴 행 {len(unused)}개 {unused[:3]}" if unused else ""))


if __name__ == "__main__":
    main()
