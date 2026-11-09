"""AI-8 오탐 테스트셋 평가: AI-6 추론 결과(events.csv) vs COM-5 정답 라벨

사용법:
  python ai/tools/eval_ai8.py --events events.csv --labels gt_P1.csv gt_P4.csv ... --meta meta.csv \
      --light light.csv --windows windows.csv --out runs_ai8/before --tag 조정 전
  # 임계값 조정 후 결과는 조정에 쓴 장소를 빼고 보고
  python ai/tools/eval_ai8.py ... --out runs_ai8/after --tag 조정 후 --report-places P2 P4 P5

입력
  events.csv : video, event_id, zone_id, level, action, start_sec, end_sec, max_prob   (AI-6 출력, 경보 1건 = 1행)
  labels(정답): video, label, start_sec, end_sec, labeler, note
                - I1 = 침입 연기 구간 (시작·끝)
                - N5 = 정상 행동 (로그의 행동 구간 시작·끝, 한 시점이면 start_sec = end_sec). 한 영상에 여러 행 가능
                - 정상 영상은 행이 없어도 됨 (영상 전체가 정상)
  meta.csv   : video, place, scene, lighting, clothing [, duration_sec]   (파일명·로그에서 스크립트로 생성)
                duration_sec이 없으면 light.csv의 마지막 초 + 1을 영상 길이로 씀
  light.csv  : video, sec, brightness   (1초 단위 평균 밝기, 센서등 켜짐·꺼짐 판정용)
  windows.csv: video, start_sec, end_sec, p_normal, p_symptom, p_intrusion, p_climb ...   (선택, 창 단위 AUC용)

판정 (기본값은 옵션으로 바꿀 수 있음)
  - 탐지: I1 구간 [시작, 끝 + --grace]과 겹치는 경보가 있으면 탐지. 지연 = 첫 경보의 alert_sec(알림 시각) − I1 시작 (음수면 연기 전에 이미 경보)
  - 오경보: 어떤 I1 구간(+grace)과도 겹치지 않는 경보. 정상 시간 = 영상 길이 − I1 구간(+grace)
  - N5 근처 오경보: N5 행동 구간 [시작 −--n5-before, 끝 +--n5-after]과 겹치는 오경보 (어떤 정상 행동 때 오경보가 났는지 note로 확인)
  - 조명: 장소별 밝기 기준값(--light-thr, 없으면 장소별 오츠 방법으로 자동)으로 초마다 켜짐/꺼짐,
          --light-min-run초 미만으로 바뀐 것은 무시. 오경보 시작이 켜짐·꺼짐 전환 ±--switch-win초 안이면 '전환과 겹침'
  - 조명별 비교에서는 N5_lit(중간 소등이 섞임)만 빼고, 장면별 표에서는 N5끼리 묶음
  - 창 AUC(--windows): 양성 = I1 영상에서 창 중심이 I1 구간 안인 창, 음성 = 정상 영상(I1 아닌 장면)의 모든 창,
          점수 = --auc-score (기본 p_intrusion, '1-p_normal'도 가능). 참고로 'I1 영상의 모든 창을 양성'으로 본 값도 같이 적음
결과: <out>/report.md, report.json, events_matched.csv, i1_matched.csv, light_thresholds.csv[, window_auc.csv]
"""
import argparse
import csv
import json
import os
import re
from collections import Counter, defaultdict

import numpy as np


# ───────────────────────── 입력 ─────────────────────────

def read_csv(paths):
    rows = []
    for p in paths if isinstance(paths, (list, tuple)) else [paths]:
        with open(p, newline="", encoding="utf-8-sig") as f:
            rows += [{k.strip(): (v or "").strip() for k, v in r.items() if k} for r in csv.DictReader(f)]
    return rows


def f(x, default=np.nan):
    try:
        return float(x)
    except (TypeError, ValueError):
        return default


def parse_name(v):
    """COM5_P1_I1-A18_lit_01.mp4 → place P1, scene I1-A18, lighting lit. 규칙에 안 맞으면 None
    장소 칸은 P(COM-5 장소) 또는 D(COM-8 문, 예: COM8_D01_N6_lit_01.mp4)로 시작"""
    parts = os.path.splitext(os.path.basename(v))[0].split("_")
    if len(parts) < 4 or not re.match(r"[PD]\d", parts[1].upper()):
        return None
    return {"video": v, "place": parts[1].upper(), "scene": parts[2], "lighting": parts[3], "clothing": ""}


def otsu(values):
    """밝기 값들을 두 덩어리로 나누는 기준값 (오츠 방법). 값이 거의 한 덩어리면 None"""
    v = np.asarray(values, float)
    v = v[~np.isnan(v)]
    if len(v) < 10 or v.max() - v.min() < 5:
        return None
    hist, edges = np.histogram(v, bins=64)
    mids = (edges[:-1] + edges[1:]) / 2
    w0 = np.cumsum(hist); w1 = w0[-1] - w0
    m0 = np.cumsum(hist * mids) / np.maximum(w0, 1)
    m1 = (np.sum(hist * mids) - np.cumsum(hist * mids)) / np.maximum(w1, 1)
    between = w0 * w1 * (m0 - m1) ** 2
    k = int(np.argmax(between[:-1]))
    return float((m0[k] + m1[k]) / 2)  # 두 덩어리 평균의 가운데 (어두운 쪽·밝은 쪽에서 같은 거리)


def light_states(secs, bright, thr, min_run):
    """초마다 켜짐(1)/꺼짐(0), min_run초 미만 짧은 구간은 앞 상태로 메움. 반환: (secs, state, 전환 시각 목록)"""
    order = np.argsort(secs)
    s, b = np.asarray(secs)[order], np.asarray(bright)[order]
    st = (b >= thr).astype(int)
    i = 0
    while i < len(st):  # 짧게 튄 구간 제거
        j = i
        while j + 1 < len(st) and st[j + 1] == st[i]:
            j += 1
        if i > 0 and j - i + 1 < min_run:
            st[i:j + 1] = st[i - 1]
        i = j + 1
    switches = [float(s[k]) for k in range(1, len(st)) if st[k] != st[k - 1]]
    return s, st, switches


# ───────────────────────── 평가 ─────────────────────────

def overlap(a0, a1, b0, b1):
    return a0 <= b1 and b0 <= a1


def evaluate(videos, args):
    """videos: {video: dict(meta, events, i1, n5, light)} → 경보별 판정 행, I1별 판정 행, 영상별 정상 시간"""
    ev_rows, i1_rows, vid_rows = [], [], []
    for v, d in sorted(videos.items()):
        m = d["meta"]
        i1 = d["i1"]
        dur = d["duration"]
        busy = sum(max(0.0, min(dur, e + args.grace) - max(0.0, s)) for s, e in i1)
        vid_rows.append({**m, "video": v, "duration_sec": dur, "normal_sec": max(0.0, dur - busy)})
        for k, (s, e) in enumerate(i1):
            hits = [x for x in d["events"] if overlap(x["start"], x["end"], s, e + args.grace)]
            first = min((x["alert"] for x in hits), default=None)  # 지연 = 알림 시각(alert_sec) − I1 시작
            i1_rows.append({**m, "video": v, "i1": k, "i1_start": s, "i1_end": e,
                            "detected": int(bool(hits)), "delay_sec": None if first is None else round(first - s, 2),
                            "n_events": len(hits)})
        sw = d["light"]["switches"] if d["light"] else []
        for x in d["events"]:
            in_i1 = any(overlap(x["start"], x["end"], s, e + args.grace) for s, e in i1)
            near_n5 = any(overlap(x["start"], x["end"], s - args.n5_before, e + args.n5_after) for s, e in d["n5"])
            near_sw = any(abs(x["start"] - t) <= args.switch_win for t in sw)
            light_on = None
            if d["light"]:
                secs, st = d["light"]["secs"], d["light"]["state"]
                idx = int(np.clip(np.searchsorted(secs, x["start"], side="right") - 1, 0, len(st) - 1))
                light_on = int(st[idx])
            ev_rows.append({**m, "video": v, "event_id": x["id"], "level": x["level"], "action": x["action"],
                            "start_sec": x["start"], "end_sec": x["end"], "max_prob": x["prob"],
                            "true_alarm": int(in_i1), "false_alarm": int(not in_i1),
                            "near_n5": int((not in_i1) and near_n5), "near_light_switch": int((not in_i1) and near_sw),
                            "light_on_at_start": light_on})
    return ev_rows, i1_rows, vid_rows


def summarize(ev_rows, i1_rows, vid_rows, places, key=None, exclude_n5=False):
    """places 안에서, key(장소·장면·조명·복장)별로 묶어 요약 행 목록"""
    def grp(r):
        if key is None:
            return "전체"
        val = r.get(key, "") or "(없음)"
        if key == "scene" and str(val).startswith("N5"):
            return "N5 (묶음)"
        return val

    def keep(r):
        if r.get("place") not in places:
            return False
        n5 = str(r.get("scene", "")).upper().startswith("N5")
        lit = "lit" in str(r.get("lighting", "")).lower() or "lit" in str(r.get("scene", "")).lower()
        return not (exclude_n5 and n5 and lit)

    out = defaultdict(lambda: {"영상": 0, "정상 시간(시간)": 0.0, "경보": 0, "오경보": 0, "N5 근처 오경보": 0,
                               "조명 전환과 겹친 오경보": 0, "I1": 0, "I1 탐지": 0, "지연": []})
    for r in vid_rows:
        if keep(r):
            o = out[grp(r)]; o["영상"] += 1; o["정상 시간(시간)"] += r["normal_sec"] / 3600
    for r in ev_rows:
        if keep(r):
            o = out[grp(r)]; o["경보"] += 1; o["오경보"] += r["false_alarm"]
            o["N5 근처 오경보"] += r["near_n5"]; o["조명 전환과 겹친 오경보"] += r["near_light_switch"]
    for r in i1_rows:
        if keep(r):
            o = out[grp(r)]; o["I1"] += 1; o["I1 탐지"] += r["detected"]
            if r["delay_sec"] is not None:
                o["지연"].append(r["delay_sec"])
    rows = []
    for g, o in sorted(out.items()):
        h = o["정상 시간(시간)"]
        rows.append({"구분": g, "영상": o["영상"], "정상 시간(시간)": round(h, 2), "오경보": o["오경보"],
                     "시간당 오경보": round(o["오경보"] / h, 2) if h > 0 else None,
                     "N5 근처 오경보": o["N5 근처 오경보"], "조명 전환과 겹친 오경보": o["조명 전환과 겹친 오경보"],
                     "I1": o["I1"], "탐지율": round(o["I1 탐지"] / o["I1"], 3) if o["I1"] else None,
                     "지연 중앙값(초)": round(float(np.median(o["지연"])), 1) if o["지연"] else None,
                     "지연 최대(초)": round(float(np.max(o["지연"])), 1) if o["지연"] else None})
    return rows


def auc(pos, neg):
    """순위 기반 AUC (동점은 0.5). 한쪽이 비면 None"""
    pos, neg = np.asarray(pos, float), np.asarray(neg, float)
    if len(pos) == 0 or len(neg) == 0:
        return None
    x = np.r_[pos, neg]
    order = np.argsort(x, kind="mergesort")
    ranks = np.empty(len(x)); xs = x[order]
    i = 0
    while i < len(xs):  # 동점은 평균 순위
        j = i
        while j + 1 < len(xs) and xs[j + 1] == xs[i]:
            j += 1
        ranks[order[i:j + 1]] = (i + j) / 2 + 1
        i = j + 1
    return round(float((ranks[:len(pos)].sum() - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg))), 3)


def window_auc(path, videos, rep_places, wide, score):
    """windows.csv로 창 단위 AUC 표 (전체·광각 제외·장소별·음성 장면별·조명별)"""
    rows = []
    for r in read_csv(path):
        v = r["video"]
        if v not in videos or videos[v]["meta"]["place"] not in rep_places:
            continue
        m = videos[v]["meta"]
        c = (f(r.get("start_sec")) + f(r.get("end_sec"))) / 2
        sc = 1 - f(r.get("p_normal")) if score == "1-p_normal" else f(r.get(score))
        if np.isnan(sc) or np.isnan(c):
            continue
        is_i1 = str(m["scene"]).upper().startswith("I1")
        sg = "N5" if str(m["scene"]).upper().startswith("N5") else str(m["scene"])
        rows.append({"place": m["place"], "sg": sg, "light": m["lighting"], "i1v": is_i1,
                     "in_i1": is_i1 and any(s <= c <= e for s, e in videos[v]["i1"]), "s": sc})
    if not rows:
        return []
    out = []
    def add(name, keep_pos, keep_neg):
        p = [r["s"] for r in rows if r["in_i1"] and keep_pos(r)]
        n = [r["s"] for r in rows if not r["i1v"] and keep_neg(r)]
        pa = [r["s"] for r in rows if r["i1v"] and keep_pos(r)]
        out.append({"구분": name, "양성 창": len(p), "음성 창": len(n), "AUC": auc(p, n),
                    "참고: I1 영상 전체 창을 양성": auc(pa, n)})
    every = lambda r: True
    add("전체", every, every)
    if wide:
        add("광각 제외", lambda r: r["place"] not in wide, lambda r: r["place"] not in wide)
    for pl in sorted({r["place"] for r in rows}):
        add(pl, lambda r, pl=pl: r["place"] == pl, lambda r, pl=pl: r["place"] == pl)
    for sg in sorted({r["sg"] for r in rows if not r["i1v"]}):
        add(f"음성 = {sg}", every, lambda r, sg=sg: r["sg"] == sg)
    for lt in sorted({r["light"] for r in rows}):
        add(f"조명 {lt} (N5_lit 제외)", lambda r, lt=lt: r["light"] == lt,
            lambda r, lt=lt: r["light"] == lt and not (r["sg"] == "N5" and lt == "lit"))
    return out


def md_table(rows):
    if not rows:
        return "(해당 없음)\n"
    cols = list(rows[0].keys())
    lines = ["| " + " | ".join(cols) + " |", "|" + "---|" * len(cols)]
    for r in rows:
        lines.append("| " + " | ".join("" if r[c] is None else str(r[c]) for c in cols) + " |")
    return "\n".join(lines) + "\n"


# ───────────────────────── main ─────────────────────────

def main():
    ap = argparse.ArgumentParser(description="AI-8 오탐 테스트셋 평가")
    ap.add_argument("--events", nargs="+", required=True)
    ap.add_argument("--labels", nargs="+", required=True, help="정답 CSV (여러 개 가능, 장소별로 나눠 만들어도 됨)")
    ap.add_argument("--meta", default="", help="없으면 파일명(COM5_<장소>_<장면>_<조명>_<번호>.mp4)에서 장소·장면·조명을 뽑음. clothing은 meta에서만")
    ap.add_argument("--light", nargs="*", default=[])
    ap.add_argument("--windows", nargs="*", default=[], help="AI-6 windows.csv (있으면 창 단위 AUC 표 추가)")
    ap.add_argument("--auc-score", default="p_intrusion", help="AUC 점수 열: p_intrusion(기본), p_climb, 1-p_normal 등")
    ap.add_argument("--report-places", nargs="*", default=[], help="이 장소만 보고 (조정 후: P2 P4 P5). 기본은 전체")
    ap.add_argument("--wide-places", nargs="*", default=["P5"], help="광각이라 따로 표시할 장소")
    ap.add_argument("--alarm-levels", nargs="*", default=[], help="이 level의 이벤트만 경보로 셈 (기본: 전부)")
    ap.add_argument("--grace", type=float, default=5.0, help="I1 끝 이후 이 초까지 울린 경보는 I1 탐지로 인정")
    ap.add_argument("--n5-before", type=float, default=5.0)
    ap.add_argument("--n5-after", type=float, default=5.0)
    ap.add_argument("--light-thr", default="", help='장소별 밝기 기준값, 예: "P1=80,P2=95" (없는 장소는 자동)')
    ap.add_argument("--light-min-run", type=int, default=2, help="이 초 미만으로 바뀐 조명 상태는 무시")
    ap.add_argument("--switch-win", type=float, default=4.0, help="조명 전환 ±이 초 안에 시작한 오경보는 '전환과 겹침'")
    ap.add_argument("--tag", default="")
    ap.add_argument("--out", default="runs_ai8")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    meta = {r["video"]: r for r in read_csv(args.meta)} if args.meta else {}
    events = defaultdict(list)
    for r in read_csv(args.events):
        if args.alarm_levels and r.get("level") not in args.alarm_levels:
            continue
        events[r["video"]].append({"id": r.get("event_id"), "level": r.get("level"), "action": r.get("action"),
                                   "start": f(r.get("start_sec")), "end": f(r.get("end_sec"), f(r.get("start_sec"))),
                                   "alert": f(r.get("alert_sec"), f(r.get("start_sec"))),
                                   "prob": f(r.get("max_prob"))})
    i1, n5 = defaultdict(list), defaultdict(list)
    bad = Counter()
    for r in read_csv(args.labels):
        lab = (r.get("label") or r.get("action") or "").upper()  # label_tool CSV는 action 열
        s, e = f(r.get("start_sec")), f(r.get("end_sec"))
        if lab.startswith("I1"):
            if np.isnan(s) or np.isnan(e) or e < s:
                bad["I1 시작·끝 이상"] += 1; continue
            i1[r["video"]].append((s, e))
        elif lab.startswith("N5"):
            if np.isnan(s):
                bad["N5 시각 없음"] += 1; continue
            n5[r["video"]].append((s, e if not np.isnan(e) and e >= s else s))  # 시점이면 시작 = 끝, 행동 구간이면 시작~끝
        else:
            bad[f"모르는 label: {lab}"] += 1

    # 조명: 장소별 기준값
    light = defaultdict(lambda: ([], []))
    for r in read_csv(args.light) if args.light else []:
        light[r["video"]][0].append(f(r.get("sec"))); light[r["video"]][1].append(f(r.get("brightness")))
    manual = {k.strip(): float(v) for k, v in (x.split("=") for x in args.light_thr.split(",") if "=" in x)}
    for v in set(events) | set(i1) | set(n5) | set(light):  # meta.csv에 없는 영상은 파일명에서 장소·장면·조명
        if v not in meta and "_NG" not in v:
            pm = parse_name(v)
            if pm is not None:
                meta[v] = pm
    by_place = defaultdict(list)
    for v, (_, b) in light.items():
        by_place[meta.get(v, {}).get("place", "?")] += b
    thr = {}
    thr_rows = []
    for pl, vals in sorted(by_place.items()):
        auto = otsu(vals)
        thr[pl] = manual.get(pl, auto)
        thr_rows.append({"place": pl, "auto(otsu)": None if auto is None else round(auto, 1),
                         "used": None if thr[pl] is None else round(thr[pl], 1),
                         "밝기 min": round(float(np.nanmin(vals)), 1), "밝기 max": round(float(np.nanmax(vals)), 1)})

    videos, missing_meta = {}, []
    for v in sorted(set(meta) | set(events) | set(i1) | set(light)):
        if "_NG" in v:
            continue  # AI-6가 처리하지 않는 촬영 실패 영상
        if v not in meta:
            pm = parse_name(v)
            if pm is None:
                missing_meta.append(v); continue
            meta[v] = pm
        m = {k: meta[v].get(k, "") for k in ("place", "scene", "lighting", "clothing")}
        lt = None
        if v in light and thr.get(m["place"]) is not None:
            secs, st, sw = light_states(light[v][0], light[v][1], thr[m["place"]], args.light_min_run)
            lt = {"secs": secs, "state": st, "switches": sw}
        dur = f(meta[v].get("duration_sec"))
        if np.isnan(dur):
            dur = (max(light[v][0]) + 1) if v in light else max([x["end"] for x in events[v]] + [e for _, e in i1[v]] + [0.0])
        videos[v] = {"meta": m, "events": events[v], "i1": sorted(i1[v]), "n5": n5[v], "light": lt, "duration": float(dur)}

    ev_rows, i1_rows, vid_rows = evaluate(videos, args)
    all_places = sorted({r["place"] for r in vid_rows})
    rep_places = args.report_places or all_places
    wide = [p for p in args.wide_places if p in all_places]
    normal_places = [p for p in rep_places if p not in wide]

    sections = []
    def add(title, places, key=None, excl=False, note=""):
        rows = summarize(ev_rows, i1_rows, vid_rows, places, key, excl)
        sections.append((title, rows, note))
        return rows

    add(f"전체 ({', '.join(rep_places)})", rep_places)
    if wide:
        add(f"광각 제외 ({', '.join(normal_places)})", normal_places)
        add(f"광각만 ({', '.join([p for p in wide if p in rep_places])})", [p for p in wide if p in rep_places])
    add("장소별", rep_places, "place")
    add("장면별 (N5는 묶음)", rep_places, "scene")
    add("조명별 (N5_lit 제외)", rep_places, "lighting", True, "N5_lit은 중간 소등이 섞여서 조명별 비교에서 뺐어요 (장면별 표에서는 N5끼리 묶음).")
    add("복장별", rep_places, "clothing")
    light_on_rows = []
    for st, name in ((1, "켜짐"), (0, "꺼짐")):
        fa = [r for r in ev_rows if r["place"] in rep_places and r["false_alarm"] and r["light_on_at_start"] == st]
        light_on_rows.append({"오경보 시작 때 조명": name, "오경보": len(fa),
                              "그중 전환 ±%gs" % args.switch_win: sum(r["near_light_switch"] for r in fa)})

    auc_rows = window_auc(args.windows, videos, rep_places, wide, args.auc_score) if args.windows else []

    with open(os.path.join(args.out, "events_matched.csv"), "w", newline="", encoding="utf-8-sig") as fp:
        if ev_rows:
            w = csv.DictWriter(fp, fieldnames=list(ev_rows[0].keys())); w.writeheader(); w.writerows(ev_rows)
    with open(os.path.join(args.out, "i1_matched.csv"), "w", newline="", encoding="utf-8-sig") as fp:
        if i1_rows:
            w = csv.DictWriter(fp, fieldnames=list(i1_rows[0].keys())); w.writeheader(); w.writerows(i1_rows)
    with open(os.path.join(args.out, "light_thresholds.csv"), "w", newline="", encoding="utf-8-sig") as fp:
        if thr_rows:
            w = csv.DictWriter(fp, fieldnames=list(thr_rows[0].keys())); w.writeheader(); w.writerows(thr_rows)

    md = [f"# AI-8 오탐 테스트셋 평가 {args.tag}".strip(), "",
          f"- 판정: I1 탐지 = I1 구간(끝 +{args.grace:g}초)과 겹치는 경보, 지연 = alert_sec − I1 시작, 오경보 = 어떤 I1과도 겹치지 않는 경보, "
          f"N5 근처 = N5 행동 구간 −{args.n5_before:g}~+{args.n5_after:g}초와 겹침, 조명 전환 겹침 = 전환 ±{args.switch_win:g}초",
          f"- 경보 level: {', '.join(args.alarm_levels) or '전부'}"]
    if bad:
        md.append(f"- ⚠️ 정답 라벨 문제로 건너뛴 행: {dict(bad)}")
    if missing_meta:
        md.append(f"- ⚠️ meta.csv에 없어서 뺀 영상 {len(missing_meta)}개: {missing_meta[:5]}")
    # 장소별 장면 구성: 촬영하지 못한 장면(예: P5 연속 정상 N5)이 결과에 빠져 있음을 밝힘
    def sgroup(sc):
        sc = str(sc).upper()
        return "N5" if sc.startswith("N5") else ("I1" if sc.startswith("I1") else sc.split("-")[0])
    cover = defaultdict(Counter)
    for r in vid_rows:
        if r["place"] in rep_places:
            cover[r["place"]][sgroup(r["scene"])] += 1
    groups = sorted({g for c in cover.values() for g in c})
    cover_rows = [{"장소": pl, **{g: cover[pl].get(g, 0) for g in groups}} for pl in sorted(cover)]
    for pl in sorted(cover):
        miss = [g for g in groups if not cover[pl].get(g)]
        if miss:
            md.append(f"- ⚠️ {pl}: {', '.join(miss)} 영상 없음 → {pl}의 해당 장면 결과는 비어 있고, 장소 간 비교 때 주의"
                      + (" (연속 정상 장면 N5 미촬영)" if "N5" in miss else ""))
    md += ["", "## 장소별 장면 구성 (영상 수)", "", md_table(cover_rows)]
    for title, rows, note in sections:
        md += ["", f"## {title}", ""] + ([note, ""] if note else []) + [md_table(rows)]
    md += ["", "## 오경보와 조명 상태", "", md_table(light_on_rows), "", "## 장소별 조명 기준값 (밝기)", "", md_table(thr_rows)]
    if auc_rows:
        md += ["", f"## 창 단위 AUC ({args.auc_score})", "",
               "양성 = I1 구간 안의 창, 음성 = 정상 영상의 모든 창. 오른쪽 열은 I1 영상의 모든 창(구간 밖 포함)을 양성으로 본 참고값이에요.",
               "", md_table(auc_rows)]
        with open(os.path.join(args.out, "window_auc.csv"), "w", newline="", encoding="utf-8-sig") as fp:
            w = csv.DictWriter(fp, fieldnames=list(auc_rows[0].keys())); w.writeheader(); w.writerows(auc_rows)
    with open(os.path.join(args.out, "report.md"), "w", encoding="utf-8") as fp:
        fp.write("\n".join(md))
    with open(os.path.join(args.out, "report.json"), "w", encoding="utf-8") as fp:
        json.dump({"args": vars(args), "sections": {t: r for t, r, _ in sections}, "light_on": light_on_rows,
                   "light_thresholds": thr_rows, "window_auc": auc_rows, "label_problems": dict(bad), "missing_meta": missing_meta},
                  fp, ensure_ascii=False, indent=2)
    print("\n".join(md))
    print("\n저장:", os.path.abspath(args.out))


if __name__ == "__main__":
    main()
