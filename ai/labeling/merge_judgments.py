#!/usr/bin/env python3
"""COM-8 두 명 판정 합치기: 구간 라벨(라벨러 A) + 클립 판정(라벨러 B) → 일치율·애매 목록·학습용 라벨

방식 (결정 문서 D-17, 11/19 합의 (나))
  - A는 label_tool로 구간을 찍는다 (--actions normal,intrusion_attempt). A의 클립 판정은 구간에서 정한다:
    intrusion_attempt 구간이 하나라도 있으면 침입, normal 구간만 있으면 정상
  - B는 영상을 보고 클립마다 정상 / 침입 / 애매만 적는다 (sheet로 만든 판정표)
  - 두 판정이 같고 장면 ID가 뜻하는 라벨(I1 → 침입, N* → 정상)과도 같은 클립만 학습에 쓴다.
    판정이 갈리거나 B가 애매로 적으면 애매(학습 제외, 평가에는 사용)

사용법 (레포 루트에서)
  # 1) B용 판정표 만들기 (영상 폴더 또는 A의 라벨 CSV에서 영상 목록을 읽음)
  python ai/labeling/merge_judgments.py sheet --videos COM8/raw/D01 --labeler 강원모 --out judge_D01_강원모.csv
  # 2) 합치기 (문 여러 개면 파일을 여러 개 줘도 됨)
  python ai/labeling/merge_judgments.py merge --segments labels_com8_D01.csv --judgments judge_D01_강원모.csv \
      --out ai/labeling/com8_merged

판정표 judge 칸: normal / intrusion_attempt / ambiguous (정상 / 침입 / 애매로 적어도 됨)

출력 (--out)
  clips.csv        : 클립별 video, door, scene, lighting, expected, judge_a, judge_b, agree, final, train, reason
  labels_train.csv : 학습에 쓸 클립의 A 구간 (label_tool 열 + door, scene, lighting)
  summary.md       : 일치율(전체·장면별·문별), 카파, 제외 사유별 수, 문·조명·장면별 촬영 수와 계획 대비 부족분
파일 이름 규칙: COM8_<문>_<장면>_<조명>_<회차>.mp4 (예: COM8_D01_N6_lit_01.mp4, COM8_P5_I1-A18_sensor_03.mp4)
  문 ID는 영문 대문자 + 숫자 (D01, P5, H1, H2 …)
"""
import argparse
import csv
import glob
import os
import re
from collections import Counter, defaultdict

VIDEO_EXT = (".mp4", ".avi", ".mov", ".mkv", ".wmv")
LABEL_FIELDS = ["video", "action", "start_frame", "end_frame", "start_sec", "end_sec", "labeler", "note"]
NORMAL, INTRUSION, AMBIG = "normal", "intrusion_attempt", "ambiguous"
JUDGE_ALIASES = {"normal": NORMAL, "정상": NORMAL, "n": NORMAL,
                 "intrusion_attempt": INTRUSION, "intrusion": INTRUSION, "침입": INTRUSION, "i": INTRUSION,
                 "ambiguous": AMBIG, "애매": AMBIG, "a": AMBIG, "?": AMBIG}
# 장면 구분표(11/19) 기준 문 하나·조명 하나 계획 회차. I1은 A17~A21 각각
PLAN = {"I1-A17": 2, "I1-A18": 2, "I1-A19": 2, "I1-A20": 2, "I1-A21": 2,
        "N1": 3, "N6": 3, "N7": 2, "N8": 2, "N9": 2, "N2": 1, "N4": 2}
LIGHTS = ("lit", "sensor")


# ───────────────────────── 입력 ─────────────────────────

def parse_name(video):
    """COM8_D01_I1-A18_lit_01.mp4 → (D01, I1-A18, lit). 규칙에 안 맞으면 빈 값"""
    parts = os.path.splitext(os.path.basename(video))[0].split("_")
    if len(parts) >= 5 and re.fullmatch(r"[A-Z]+\d+", parts[1].upper()):
        return parts[1].upper(), parts[2].upper(), parts[3].lower()
    return "", "", ""


def expected_label(scene):
    if scene.startswith("I1"):
        return INTRUSION
    if re.fullmatch(r"N\d+", scene):
        return NORMAL
    return ""


def read_csv(paths):
    rows = []
    for p in paths:
        with open(p, newline="", encoding="utf-8-sig") as f:
            rows += [{k.strip(): (v or "").strip() for k, v in r.items() if k} for r in csv.DictReader(f)]
    return rows


def norm_judge(v):
    return JUDGE_ALIASES.get(v.strip().lower(), None) if v.strip() else ""


def list_videos(src):
    if os.path.isdir(src):
        return sorted({os.path.basename(p) for p in glob.glob(os.path.join(src, "**", "*"), recursive=True)
                       if p.lower().endswith(VIDEO_EXT)})
    if src.lower().endswith(".csv"):
        return sorted({r["video"] for r in read_csv([src]) if r.get("video")})
    return [os.path.basename(src)]


# ───────────────────────── 판정 ─────────────────────────

def judge_from_segments(segs):
    """A의 구간 → (클립 판정, 문제 목록)"""
    acts = {s["action"] for s in segs}
    problems = [f"모르는 action: {a}" for a in sorted(acts - {NORMAL, INTRUSION})]
    for s in segs:
        try:
            if int(s["start_frame"]) > int(s["end_frame"]):
                problems.append(f"구간 시작 > 끝 ({s['start_frame']}~{s['end_frame']})")
        except ValueError:
            problems.append("프레임 번호 없음")
    if not segs:
        return "", problems
    return (INTRUSION if INTRUSION in acts else NORMAL), problems


def decide(expected, a, b):
    """→ (final, train, reason)"""
    if not a:
        return "", 0, "A 구간 없음"
    if not b:
        return "", 0, "B 판정 없음"
    if b == AMBIG:
        return AMBIG, 0, "B가 애매로 판정"
    if a != b:
        return AMBIG, 0, "판정 갈림"
    if expected and a != expected:
        return a, 0, "장면과 다름 (연기·장면 ID 확인)"
    return a, 1, ""


def kappa(pairs):
    """코헨 카파 (두 사람 판정 목록). 계산 불가면 None"""
    n = len(pairs)
    if n == 0:
        return None
    po = sum(a == b for a, b in pairs) / n
    ca, cb = Counter(a for a, _ in pairs), Counter(b for _, b in pairs)
    pe = sum(ca[k] * cb[k] for k in set(ca) | set(cb)) / n ** 2
    return None if pe >= 1 else round((po - pe) / (1 - pe), 3)


def merge(seg_rows, judge_rows):
    segs = defaultdict(list)
    for r in seg_rows:
        if r.get("video"):
            segs[r["video"]].append(r)
    judges, bad_judge, dup = {}, [], []
    for r in judge_rows:
        v = r.get("video", "")
        if not v:
            continue
        j = norm_judge(r.get("judge", ""))
        if j is None:
            bad_judge.append(f"{v}: {r.get('judge')}")
            j = ""
        if v in judges and judges[v]["judge"] and j and judges[v]["judge"] != j:
            dup.append(v)
        if j or v not in judges:
            judges[v] = {"judge": j, "labeler": r.get("labeler", ""), "note": r.get("note", "")}
    clips = []
    for v in sorted(set(segs) | set(judges)):
        door, scene, light = parse_name(v)
        exp = expected_label(scene)
        a, problems = judge_from_segments(segs.get(v, []))
        b = judges.get(v, {}).get("judge", "")
        final, train, reason = decide(exp, a, b)
        if problems:
            final, train, reason = final, 0, "; ".join([reason] + problems if reason else problems)
        clips.append({"video": v, "door": door, "scene": scene, "lighting": light, "expected": exp,
                      "judge_a": a, "judge_b": b, "agree": "" if not (a and b) else int(a == b),
                      "final": final, "train": train, "reason": reason,
                      "labeler_a": ",".join(sorted({s.get("labeler", "") for s in segs.get(v, [])} - {""})),
                      "labeler_b": judges.get(v, {}).get("labeler", ""), "note_b": judges.get(v, {}).get("note", "")})
    return clips, segs, {"bad_judge": bad_judge, "conflicting_rows": dup}


# ───────────────────────── 요약 ─────────────────────────

def md_table(rows, cols):
    out = ["| " + " | ".join(cols) + " |", "|" + "---|" * len(cols)]
    out += ["| " + " | ".join(str(r.get(c, "")) for c in cols) + " |" for r in rows]
    return "\n".join(out)


def agreement_rows(clips, key):
    g = defaultdict(list)
    for c in clips:
        if c["judge_a"] and c["judge_b"]:
            g[c[key] or "(이름 규칙 밖)"].append(c)
    rows = []
    for k in sorted(g):
        cs = g[k]
        rows.append({key: k, "판정 클립": len(cs), "일치": sum(c["agree"] == 1 for c in cs),
                     "일치율": f"{sum(c['agree'] == 1 for c in cs) / len(cs):.0%}",
                     "애매": sum(c["final"] == AMBIG for c in cs), "학습 사용": sum(c["train"] for c in cs)})
    return rows


def summary_md(clips, warn):
    both = [c for c in clips if c["judge_a"] and c["judge_b"]]
    pairs = [(c["judge_a"], c["judge_b"]) for c in both]
    agree = sum(a == b for a, b in pairs)
    reasons = Counter(c["reason"] for c in clips if not c["train"])
    md = ["# COM-8 두 명 판정 합치기", "",
          f"- 클립 {len(clips)}개, 두 판정 모두 있음 {len(both)}개, 학습 사용 {sum(c['train'] for c in clips)}개",
          f"- 일치율 {agree}/{len(both)}" + (f" ({agree / len(both):.1%})" if both else "")
          + f", 코헨 카파 {kappa(pairs)}",
          "- 판정 기준: A = 구간(intrusion_attempt가 있으면 침입), B = 클립 판정. 같고 장면 ID와도 같으면 학습 사용, "
          "갈리거나 B가 애매면 애매(학습 제외, 평가 사용)"]
    if warn["bad_judge"]:
        md.append(f"- ⚠️ judge 칸을 못 읽은 행 {len(warn['bad_judge'])}개: {warn['bad_judge'][:5]}")
    if warn["conflicting_rows"]:
        md.append(f"- ⚠️ 같은 영상에 서로 다른 B 판정이 여러 줄: {warn['conflicting_rows'][:5]} (마지막 줄을 씀)")
    md += ["", "## 제외 사유", "", md_table([{"사유": k, "클립": n} for k, n in reasons.most_common()], ["사유", "클립"]) if reasons
           else "(없음)", "", "## 장면별 일치", "", md_table(agreement_rows(clips, "scene"),
                                                         ["scene", "판정 클립", "일치", "일치율", "애매", "학습 사용"]),
           "", "## 문별 일치", "", md_table(agreement_rows(clips, "door"), ["door", "판정 클립", "일치", "일치율", "애매", "학습 사용"])]
    # 촬영 수 확인: 문·조명별 장면 수 vs 계획
    have = Counter((c["door"], c["lighting"], c["scene"]) for c in clips if c["door"])
    short = []
    for door in sorted({c["door"] for c in clips if c["door"]}):
        for lt in LIGHTS:
            for sc, n in PLAN.items():
                if have[(door, lt, sc)] < n:
                    short.append({"door": door, "lighting": lt, "scene": sc, "계획": n, "있음": have[(door, lt, sc)]})
    md += ["", "## 촬영 수 확인 (장면 구분표 계획 대비 부족분)", "",
           md_table(short, ["door", "lighting", "scene", "계획", "있음"]) if short else "계획만큼 다 있어요."]
    disagree = [c for c in clips if c["final"] == AMBIG or "장면과 다름" in c["reason"]]
    if disagree:
        md += ["", "## 다시 볼 클립 (애매·장면과 다름)", "",
               md_table(disagree, ["video", "expected", "judge_a", "judge_b", "reason", "note_b"])]
    return "\n".join(md) + "\n"


# ───────────────────────── 명령 ─────────────────────────

def cmd_sheet(args):
    videos = []
    for s in args.videos:
        videos += list_videos(s)
    videos = sorted(set(videos))
    if not videos:
        raise SystemExit("영상을 못 찾았어요: " + ", ".join(args.videos))
    if os.path.exists(args.out) and not args.force:
        raise SystemExit(f"{args.out}이 이미 있어요. 덮어쓰려면 --force (이미 적은 판정이 지워져요)")
    with open(args.out, "w", newline="", encoding="utf-8-sig") as f:  # 엑셀에서 한글이 안 깨지게 BOM
        w = csv.DictWriter(f, fieldnames=["video", "door", "scene", "lighting", "judge", "labeler", "note"])
        w.writeheader()
        for v in videos:
            door, scene, light = parse_name(v)
            w.writerow({"video": v, "door": door, "scene": scene, "lighting": light, "judge": "",
                        "labeler": args.labeler, "note": ""})
    odd = [v for v in videos if not parse_name(v)[0]]
    print(f"판정표 {args.out}: 영상 {len(videos)}개" + (f" (이름 규칙 밖 {len(odd)}개: {odd[:3]})" if odd else ""))
    print("judge 칸에 normal / intrusion_attempt / ambiguous (정상 / 침입 / 애매)를 적어 주세요. "
          "장면 ID를 보고 정하지 말고 영상만 보고 정해요.")


def cmd_merge(args):
    clips, segs, warn = merge(read_csv(args.segments), read_csv(args.judgments))
    os.makedirs(args.out, exist_ok=True)
    cols = ["video", "door", "scene", "lighting", "expected", "judge_a", "judge_b", "agree", "final", "train",
            "reason", "labeler_a", "labeler_b", "note_b"]
    with open(os.path.join(args.out, "clips.csv"), "w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=cols)
        w.writeheader()
        w.writerows(clips)
    with open(os.path.join(args.out, "labels_train.csv"), "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=LABEL_FIELDS + ["door", "scene", "lighting"], extrasaction="ignore")
        w.writeheader()
        for c in clips:
            if c["train"]:
                for s in segs[c["video"]]:
                    w.writerow({**s, "door": c["door"], "scene": c["scene"], "lighting": c["lighting"]})
    md = summary_md(clips, warn)
    with open(os.path.join(args.out, "summary.md"), "w", encoding="utf-8") as f:
        f.write(md)
    print(md)
    print("저장:", os.path.abspath(args.out))


def main():
    ap = argparse.ArgumentParser(description="COM-8 두 명 판정 합치기")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("sheet", help="B용 판정표 만들기")
    p.add_argument("--videos", nargs="+", required=True, help="영상 폴더·영상 파일 또는 A의 라벨 CSV")
    p.add_argument("--labeler", default="")
    p.add_argument("--out", required=True)
    p.add_argument("--force", action="store_true")
    p.set_defaults(func=cmd_sheet)
    p = sub.add_parser("merge", help="A 구간 + B 판정 합치기")
    p.add_argument("--segments", nargs="+", required=True, help="A의 label_tool CSV")
    p.add_argument("--judgments", nargs="+", required=True, help="B의 판정표 CSV")
    p.add_argument("--out", required=True)
    p.set_defaults(func=cmd_merge)
    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
