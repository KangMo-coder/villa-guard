"""AI-5 경보 규칙 시뮬레이션: AI-6 windows.csv로 규칙만 바꿔 COM-5 오경보·탐지를 다시 계산 (재추론 불필요)

사용법:
  python ai/tools/sim_alarm.py --windows <ai6_com5>/windows.csv --light <ai6_com5>/light.csv \
      --labels gt_P1.csv gt_P2.csv gt_P3.csv gt_P4.csv gt_P5.csv --out runs_ai5
결과: <out>/sim_alarm.md (표), <out>/sim_alarm.csv (규칙 x 장소 묶음 전체)

규칙 (inference/alarm.py를 그대로 불러 씀, 병합 30초·최대 180초·연속 판정 0.8초는 settings.yaml 값)
  - 임계값 th, 연속 구간 수 k
  - 지속 시간 D초: 이벤트가 D초 이상 이어질 때만 SUSPECT로 셈 (알림 시각 = max(원래 알림 시각, 시작 + D)).
    D초보다 짧은 이벤트는 Should의 CAUTION 후보 (지금은 알림 없음)
판정 (AI-8 eval_ai8.py와 같은 정의)
  - 탐지: I1 구간 [시작, 끝 + 5초]과 겹치는 경보가 있으면 탐지. 지연 = 첫 경보 알림 시각 − I1 시작
  - 오경보: 어떤 I1(+5초)과도 겹치지 않는 경보. 정상 시간 = 영상 길이(light.csv 마지막 초 + 1) − I1(+5초)
"""
import argparse
import csv
import os
import re
import sys
from collections import defaultdict

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "..", "inference"))
from alarm import detect_events  # noqa: E402

BASE = {"th": 0.7, "k": 5, "merge_gap_sec": 30, "max_event_sec": 180, "gap_tol_sec": 0.8}
GRACE = 5.0
GROUPS = {"전체(P1–P5)": ["P1", "P2", "P3", "P4", "P5"], "P2·P4·P5": ["P2", "P4", "P5"], "광각 제외(P1–P4)": ["P1", "P2", "P3", "P4"]}
RULES = ([("기준", 0.7, 5, 0)]
         + [(f"th {th}", th, 5, 0) for th in (0.8, 0.9, 0.95, 0.98)]
         + [(f"k {k}", 0.7, k, 0) for k in (3, 8, 10, 15)]
         + [(f"th {th}·k 10", th, 10, 0) for th in (0.9, 0.95, 0.98)]
         + [(f"지속 {d}초", 0.7, 5, d) for d in (10, 15, 20, 30)])


def read_csv(path):
    with open(path, newline="", encoding="utf-8-sig") as f:
        return list(csv.DictReader(f))


def place_scene(v):
    m = re.match(r"COM5_(P\d)_([A-Z]\d)", os.path.basename(v))
    return (m.group(1), m.group(2)) if m else ("?", "?")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--windows", required=True)
    ap.add_argument("--light", required=True)
    ap.add_argument("--labels", nargs="+", required=True)
    ap.add_argument("--out", default="runs_ai5")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    gt = defaultdict(list)
    for p in args.labels:
        for r in read_csv(p):
            if r["action"].strip() == "I1":
                gt[r["video"]].append((float(r["start_sec"]), float(r["end_sec"])))
    length = {}
    for r in read_csv(args.light):
        length[r["video"]] = max(length.get(r["video"], 0.0), float(r["sec"]) + 1)
    wins = defaultdict(list)
    for r in read_csv(args.windows):
        for k in ("start_sec", "end_sec", "p_normal", "p_symptom", "p_intrusion", "p_climb"):
            r[k] = float(r[k])
        wins[r["video"]].append(r)
    videos = sorted(v for v in length if "_NG" not in v)

    rows = []
    for name, th, k, dur in RULES:
        cfg = dict(BASE, th=th, k=k)
        ev_by = {}
        for v in videos:
            evs = detect_events(wins.get(v, []), cfg, v, "sim", "sim")
            if dur:
                kept = []
                for e in evs:
                    if e["end_sec"] - e["start_sec"] >= dur:
                        e["alert_sec"] = max(e["alert_sec"], e["start_sec"] + dur)
                        kept.append(e)
                evs = kept
            ev_by[v] = evs
        for gname, places in GROUPS.items():
            fa, normal, det, n, lat = 0, 0.0, 0, 0, []
            scene_fa = defaultdict(lambda: [0, 0])  # 정상 장면별 [경보 난 영상, 영상]
            for v in videos:
                pl, sc = place_scene(v)
                if pl not in places:
                    continue
                segs, evs, L = gt.get(v, []), ev_by[v], length[v]
                normal += max(L - sum(min(e + GRACE, L) - s for s, e in segs), 0.0)
                for e in evs:
                    if not any(e["start_sec"] <= ge + GRACE and e["end_sec"] >= gs for gs, ge in segs):
                        fa += 1
                for gs, ge in segs:
                    n += 1
                    hit = [e for e in evs if e["start_sec"] <= ge + GRACE and e["end_sec"] >= gs]
                    if hit:
                        det += 1
                        lat.append(min(e["alert_sec"] for e in hit) - gs)
                if not segs:
                    scene_fa[sc][1] += 1
                    scene_fa[sc][0] += int(bool(evs))
            h = normal / 3600
            rows.append({"규칙": name, "th": th, "k": k, "지속(초)": dur, "장소": gname, "오경보": fa,
                         "정상 시간(시간)": round(h, 3), "시간당 오경보": round(fa / h, 1),
                         "I1 탐지": f"{det}/{n}", "탐지율": round(det / n, 3) if n else None,
                         "지연 중앙값(초)": round(float(np.median(lat)), 1) if lat else None,
                         **{f"경보 영상 {s}": f"{a}/{b}" for s, (a, b) in sorted(scene_fa.items())}})

    with open(os.path.join(args.out, "sim_alarm.csv"), "w", newline="", encoding="utf-8-sig") as fp:
        keys = list(dict.fromkeys(k for r in rows for k in r))
        w = csv.DictWriter(fp, fieldnames=keys)
        w.writeheader()
        w.writerows(rows)
    md = ["# AI-5 경보 규칙 시뮬레이션 (COM-5, 최종 모델 unified-gru-0.1)", "",
          "병합 30초·최대 180초는 그대로, 아래 값만 바꿈. 판정은 AI-8과 같음(I1 끝 +5초 인정, 정상 시간 = 영상 길이 − I1).", ""]
    for gname in GROUPS:
        md += [f"## {gname}", "", "| 규칙 | 시간당 오경보 | I1 탐지 | 지연 중앙값(초) | 경보 난 정상 영상 (N1·N2·N4·N5) |", "|---|---|---|---|---|"]
        for r in rows:
            if r["장소"] != gname:
                continue
            sc = " · ".join(r.get(f"경보 영상 {s}", "-") for s in ("N1", "N2", "N4", "N5"))
            md.append(f"| {r['규칙']} | {r['시간당 오경보']} | {r['I1 탐지']} | {r['지연 중앙값(초)']} | {sc} |")
        md.append("")
    txt = "\n".join(md)
    open(os.path.join(args.out, "sim_alarm.md"), "w", encoding="utf-8").write(txt)
    print(txt)


if __name__ == "__main__":
    main()
