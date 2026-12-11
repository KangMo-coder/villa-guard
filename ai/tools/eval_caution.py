"""AI-16: 문 앞 체류 시간(T1)으로 CAUTION(LOITERING)을 열 때 후보 비교 (COM-5)

입력
  features_frames.csv  rescore_poses.py 출력 (door_zone: 발 위치가 도어락에서 몸통 × 3 안)
  windows.csv          같은 실행의 GRU 구간 확률 (SUSPECT 시뮬레이션용)
  labels/*.csv         I1 구간 (gt_P1~3, labels_com5_P4·P5)
  --alarm-dir          alarm.py 폴더 (기본: 레포 inference)

사용법 (레포 루트에서)
  python ai/tools/eval_caution.py --frames <rescore_poses 출력>/features_frames.csv --windows <같은 출력>/windows.csv \\
      --labels <COM-5 라벨 폴더(gt_P1~3, labels_com5_P4·P5)> --out runs/caution_t1

CAUTION 규칙 (워커에 넣을 것과 같은 규칙)
  - 문 앞(door_zone) 프레임이 이어지는 '체류'를 본다. 문 앞이 아니거나 사람이 안 잡힌 시간이 bridge초 이하면 이어진 것으로
  - 체류가 T1초를 넘으면 CAUTION 이벤트 (started_at = 체류 시작)
  - 마지막 문 앞 프레임 후 merge초(30) 동안 다시 문 앞이 아니면 종료 (SUSPECT와 같은 병합)
SUSPECT: alarm.py 체류 규칙 (th 0.5, 14초 중 40%, 재진입 2초) = 12/9 데모 설정
상향: CAUTION이 열려 있는 동안 SUSPECT 조건이 채워짐 → 같은 이벤트를 SUSPECT로 PATCH
"""
import argparse
import glob
import json
import os
import sys

import numpy as np
import pandas as pd


def caution_events(t, zone, T1, bridge=2.0, merge=30.0):
    evs, run_start, last_in, ev = [], None, None, None
    for ti, z in zip(t, zone):
        if ev is not None and ti - ev["last"] > merge:
            evs.append(ev)
            ev = None
        if not z:
            continue
        if last_in is None or ti - last_in > bridge:
            run_start = ti
        last_in = ti
        if ev is not None:
            ev["last"] = ti
        elif ti - run_start >= T1:
            ev = {"start": run_start, "alert": ti, "last": ti}
    if ev is not None:
        evs.append(ev)
    return evs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--frames", required=True)
    ap.add_argument("--windows", required=True)
    ap.add_argument("--labels", required=True)
    ap.add_argument("--alarm-dir", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "inference"))
    ap.add_argument("--out", required=True)
    ap.add_argument("--t1", default="10,15,20,30,45")
    ap.add_argument("--bridge", type=float, default=2.0)
    a = ap.parse_args()
    sys.path.insert(0, a.alarm_dir)
    import alarm

    f = pd.read_csv(a.frames)
    f["stem"] = f.video.str.rsplit(".", n=1).str[0]
    w = pd.read_csv(a.windows)
    w["stem"] = w.video.str.rsplit(".", n=1).str[0]
    lab = pd.concat([pd.read_csv(p, encoding="utf-8-sig") for p in glob.glob(os.path.join(a.labels, "*_P*.csv"))])
    lab = lab[lab.action == "I1"]
    lab["stem"] = lab.video.str.rsplit(".", n=1).str[0]
    i1 = lab.groupby("stem").agg(s=("start_sec", "min"), e=("end_sec", "max"))

    cfg = {"th": 0.5, "k": 5, "merge_gap_sec": 30, "max_event_sec": 180, "gap_tol_sec": 0.8,
           "dwell_sec": 14, "dwell_frac": 0.4, "dwell_reset_sec": 2.0}
    sus = {}
    for stem, g in w.groupby("stem"):
        rows = [{**r, "zone_id": r["zone_id"] if isinstance(r["zone_id"], str) else ""} for r in g.to_dict("records")]
        sus[stem] = sorted(e["alert_sec"] for e in alarm.detect_events(rows, cfg, stem, "cam", "m"))

    T1s = [float(x) for x in a.t1.split(",")]
    per_clip = []
    for stem, g in f.groupby("stem"):
        g = g.sort_values("t")
        place, scene = stem.split("_")[1], stem.split("_")[2]
        dur = float(g.t.max()) + 1 / 15
        zone = (g.door_zone.fillna(0).astype(int) == 1).to_numpy()
        t = g.t.to_numpy()
        # 가장 긴 문 앞 체류 (bridge 이하 끊김은 이어서)
        longest, rs, li = 0.0, None, None
        for ti, z in zip(t, zone):
            if not z:
                continue
            if li is None or ti - li > a.bridge:
                rs = ti
            li = ti
            longest = max(longest, ti - rs)
        s_alerts = sus.get(stem, [])
        row = {"stem": stem, "place": place, "scene": scene, "dur": dur, "longest_dwell": round(longest, 2),
               "suspect_alert": s_alerts[0] if s_alerts else np.nan, "n_suspect": len(s_alerts)}
        if stem in i1.index:
            row["i1_start"], row["i1_end"] = i1.loc[stem, "s"], i1.loc[stem, "e"]
        for T1 in T1s:
            evs = caution_events(t, zone, T1, a.bridge)
            row[f"n_{T1:g}"] = len(evs)
            row[f"alert_{T1:g}"] = evs[0]["alert"] if evs else np.nan
            # 상향: CAUTION 이 열려 있는 동안 SUSPECT 가 채워짐
            up = 0
            for ev in evs:
                if any(ev["alert"] <= s <= ev["last"] + 30 for s in s_alerts):
                    up += 1
            row[f"up_{T1:g}"] = up
        per_clip.append(row)
    pc = pd.DataFrame(per_clip)
    os.makedirs(a.out, exist_ok=True)
    pc.to_csv(os.path.join(a.out, "caution_clips.csv"), index=False, encoding="utf-8-sig")

    def summarize(d, label):
        out = []
        i1c = d[d.scene.str.startswith("I1")]
        n12 = d[d.scene.isin(["N1", "N2"])]
        n4 = d[d.scene == "N4"]
        n5 = d[d.scene == "N5"]
        for T1 in T1s:
            k = f"{T1:g}"
            has = i1c[f"n_{k}"] > 0
            first = i1c[has & (i1c[f"alert_{k}"] < i1c.suspect_alert.fillna(np.inf))]
            delay = (i1c.loc[has, f"alert_{k}"] - i1c.loc[has, "i1_start"]).median()
            out.append({
                "평가": label, "T1(초)": T1,
                "N1·N2 CAUTION 클립": f"{int((n12[f'n_{k}'] > 0).sum())}/{len(n12)}",
                "N5 CAUTION/시간": round(n5[f"n_{k}"].sum() / (n5.dur.sum() / 3600), 1) if len(n5) else np.nan,
                "N4 CAUTION 클립": f"{int((n4[f'n_{k}'] > 0).sum())}/{len(n4)}",
                "I1 CAUTION 클립": f"{int(has.sum())}/{len(i1c)}",
                "I1 SUSPECT보다 먼저": f"{len(first)}/{len(i1c)}",
                "I1 상향": f"{int((i1c[f'up_{k}'] > 0).sum())}/{len(i1c)}",
                "I1 SUSPECT 없음→CAUTION만": f"{int((has & i1c.suspect_alert.isna()).sum())}/{int(i1c.suspect_alert.isna().sum())}",
                "I1 CAUTION 지연 중앙값(초)": round(float(delay), 1) if has.any() else np.nan,
            })
        return out

    groups = [("조정 P1·P3", pc[pc.place.isin(["P1", "P3"])]),
              ("확인 P2·P4", pc[pc.place.isin(["P2", "P4"])]),
              ("확인 P5(광각)", pc[pc.place == "P5"])]
    table = pd.DataFrame(sum((summarize(d, l) for l, d in groups), []))
    table.to_csv(os.path.join(a.out, "caution_t1.csv"), index=False, encoding="utf-8-sig")
    base = {l: {"SUSPECT I1": f"{int(d[d.scene.str.startswith('I1')].suspect_alert.notna().sum())}/"
                              f"{int(d.scene.str.startswith('I1').sum())}",
                "N1·N2 SUSPECT 클립": f"{int((d[d.scene.isin(['N1','N2'])].n_suspect > 0).sum())}/"
                                     f"{int(d.scene.isin(['N1','N2']).sum())}",
                "N4 longest dwell 중앙값": round(float(d[d.scene == 'N4'].longest_dwell.median()), 1),
                "N1 longest dwell 중앙값·최대": [round(float(d[d.scene == 'N1'].longest_dwell.median()), 1),
                                              round(float(d[d.scene == 'N1'].longest_dwell.max()), 1)],
                "N2 longest dwell 최대": round(float(d[d.scene == 'N2'].longest_dwell.max()), 1),
                "I1 longest dwell 중앙값": round(float(d[d.scene.str.startswith('I1')].longest_dwell.median()), 1)}
            for l, d in groups}
    json.dump({"suspect_cfg": cfg, "bridge": a.bridge, "baseline": base}, open(os.path.join(a.out, "caution_meta.json"), "w"),
              ensure_ascii=False, indent=1)
    pd.set_option("display.width", 250)
    print(table.to_string(index=False))
    print(json.dumps(base, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
