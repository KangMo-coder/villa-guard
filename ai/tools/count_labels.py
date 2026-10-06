"""AIHub 라벨 통계 스크립트 (월담탐지 데이터 검증용)

영상은 받지 말고 라벨 파일(XML/JSON)만 먼저 받아서 돌리면 됩니다.

사용법:
  python count_labels.py xml  <폴더 또는 zip>   # 이상행동 CCTV 영상 (zip을 그대로 넣어도 됨, 압축 해제 불필요)
  python count_labels.py json <폴더> [코드]   # 주거 및 공용 공간 (라벨 zip 폴더 그대로, 기본 코드 C021=주거침입-문)

출력:
  - 이벤트/범죄유형별 클립 수
  - 주간/야간, 실내/실외, 촬영 장소 분포
  - 동작(action)·구간(block)별 구간 수, 등장 클립 수, 총 길이(초)
"""
import csv
import glob
import json
import zipfile
import os
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict

# 주거 및 공용 공간 데이터셋 코드표 (데이터 설명서 기준, 침입 관련만)
CODE_NAMES = {
    "C021": "주거침입-문",
    "A17": "초인종을 계속 누름",
    "A18": "문 오픈 계속 시도",
    "A19": "문을 발로 계속 참",
    "A20": "문 안쪽을 보려고 계속 시도",
    "A21": "문을 오래 두드림",
    "SY15": "사람이 문앞으로 다가가 서성거림",
    "SY16": "사람이 문앞으로 다가가 서있음",
    "SY17": "사람이 문앞으로 다가가 앉아있음",
}


def show(title, counter, extra=None, fps=30.0):
    print(f"\n[{title}]")
    for key, n in counter.most_common():
        label = f"{key} ({CODE_NAMES[key]})" if key in CODE_NAMES else key
        line = f"  {label or '(빈 값)'}: {n}"
        if extra:
            clips, frames = extra
            line += f"  | 클립 {len(clips[key])}개 | 약 {frames[key] / fps:.0f}초"
        print(line)


def iter_xml(root):
    """폴더 안의 .xml, 그리고 .zip 안의 .xml을 압축 해제 없이 읽는다."""
    paths = [root] if os.path.isfile(root) else glob.glob(os.path.join(root, "**", "*"), recursive=True)
    for p in paths:
        if p.lower().endswith(".xml"):
            with open(p, "rb") as fp:
                yield p, fp.read()
        elif p.lower().endswith(".zip"):
            with zipfile.ZipFile(p) as z:
                names = z.namelist()
                exts = Counter(os.path.splitext(n)[1].lower() or "(폴더)" for n in names)
                print(f"[{os.path.basename(p)}] 항목 {len(names)}개, 확장자별: {dict(exts.most_common())}")
                if not exts.get(".xml"):
                    print("  XML이 없어요. 앞쪽 항목 10개:")
                    for n in names[:10]:
                        print("   ", n)
                for name in names:
                    if name.lower().endswith(".xml"):
                        yield f"{os.path.basename(p)}:{name}", z.read(name)


def xml_stats(root):
    events, times, inout, places = Counter(), Counter(), Counter(), Counter()
    seg, frames, clips = Counter(), Counter(), defaultdict(set)
    fps_seen = Counter()
    cams, chars, pops = Counter(), Counter(), Counter()
    rows = []  # 동작 구간 목록 → segments.csv
    n_files = 0
    for f, raw in iter_xml(root):
        n_files += 1
        try:
            t = ET.fromstring(raw)
        except ET.ParseError:
            print("  파싱 실패:", f)
            continue
        events[(t.findtext("event/eventname") or "").strip()] += 1
        times[(t.findtext("header/time") or "").strip()] += 1
        inout[(t.findtext("header/inout") or "").strip()] += 1
        places[(t.findtext("header/location") or "").strip()] += 1
        fps_seen[(t.findtext("header/fps") or "").strip()] += 1
        vname = (t.findtext("filename") or os.path.basename(f)).strip()
        m = re.search(r"cam\d+", vname, re.I)
        cams[m.group(0).lower() if m else "(파일명에 cam 없음)"] += 1
        chars[(t.findtext("header/character") or "").strip()] += 1
        pops[(t.findtext("header/population") or "").strip()] += 1
        for act in t.iter("action"):
            name = (act.findtext("actionname") or "").strip()
            for fr in act.findall("frame"):
                try:
                    s, e = int(fr.findtext("start")), int(fr.findtext("end"))
                except (TypeError, ValueError):
                    continue
                seg[name] += 1
                frames[name] += max(e - s + 1, 0)
                clips[name].add(f)
                rows.append([f, (t.findtext("filename") or "").strip(), name, s, e,
                             (t.findtext("header/time") or "").strip(),
                             (t.findtext("header/location") or "").strip()])
    print(f"XML 파일 {n_files}개")
    out = "segments_" + os.path.splitext(os.path.basename(os.path.normpath(root)))[0] + ".csv"
    with open(out, "w", newline="", encoding="utf-8-sig") as fp:
        w = csv.writer(fp)
        w.writerow(["xml", "video", "action", "start_frame", "end_frame", "time", "location"])
        w.writerows(rows)
    print(f"동작 구간 목록 저장: {out} (입력 파일마다 따로 저장됨)")
    show("이벤트별 클립 수", events)
    show("시간대(time)", times)
    show("실내/실외(inout)", inout)
    show("장소(location)", places)
    show("fps", fps_seen)
    show("카메라(파일명의 cam 번호)", cams)
    show("인물 특성(character: 성별·연령대)", chars)
    show("인원수(population)", pops)
    fps = float(fps_seen.most_common(1)[0][0] or 30) if fps_seen else 30.0
    show("동작별 구간 수", seg, (clips, frames), fps)


def iter_json_names(root):
    """폴더 안의 .json, 그리고 .zip 안의 .json 이름을 (출처, 이름, 읽기함수)로 돌려준다."""
    paths = [root] if os.path.isfile(root) else sorted(glob.glob(os.path.join(root, "**", "*"), recursive=True))
    for p in paths:
        if p.lower().endswith(".json"):
            yield "(폴더)", p, (lambda p=p: open(p, "rb").read())
        elif p.lower().endswith(".zip"):
            z = zipfile.ZipFile(p)
            for name in z.namelist():
                if name.lower().endswith(".json"):
                    yield os.path.basename(p), name, (lambda z=z, name=name: z.read(name))


def json_stats(root, code="C021"):
    """모든 파일은 파일명으로 범죄유형만 세고, code(기본 C021 주거침입-문)로 시작하는 파일만 열어서 자세히 본다."""
    crime_all = Counter()
    code_by_zip = Counter()
    day_night, places = Counter(), Counter()
    seg, frames, clips = Counter(), Counter(), defaultdict(set)
    kp_frames = Counter()
    n_parsed, shown_structure = 0, False
    rows = []
    for src, name, read in iter_json_names(root):
        base = os.path.basename(name)
        c = base.split("_")[0]
        crime_all[c] += 1
        if c != code:
            continue
        code_by_zip[src] += 1
        try:
            d = json.loads(read().decode("utf-8-sig"))
        except (json.JSONDecodeError, UnicodeDecodeError):
            print("  파싱 실패:", src, name)
            continue
        n_parsed += 1
        md = d.get("metadata", {})
        day_night[md.get("Day_night", "?")] += 1
        places[md.get("place", "?")] += 1
        items = d.get("file", [])
        items = [items] if isinstance(items, dict) else items
        for item in items:
            if not shown_structure:
                print("JSON 구조 확인(첫 파일):", list(d.keys()), "| file 항목 키:", list(item.keys()))
                fr = item.get("frames") or []
                if fr:
                    f0 = fr[0]
                    print("  frames[0] 키:", list(f0.keys()))
                    ps = f0.get("persons") or []
                    if ps:
                        print("  persons[0] 예시:", str(ps[0])[:300])
                shown_structure = True
            for f in item.get("frames") or []:
                if any(p.get("keypoints") for p in (f.get("persons") or [])):
                    kp_frames["키포인트 있는 프레임"] += 1
                kp_frames["전체 프레임"] += 1
            for b in item.get("videos", {}).get("block_information", []):
                key = b.get("block_detail", "?")
                try:
                    s, e = int(b["start_frame_index"]), int(b["end_frame_index"])
                except (KeyError, TypeError, ValueError):
                    s = e = 0
                seg[key] += 1
                frames[key] += max(e - s + 1, 0)
                clips[key].add(base)
                rows.append([src, base, key, b.get("block_type", ""), s, e, md.get("Day_night", ""), md.get("place", "")])
    out = f"blocks_{code}.csv"
    with open(out, "w", newline="", encoding="utf-8-sig") as fp:
        w = csv.writer(fp)
        w.writerow(["zip", "json", "block", "block_type", "start_frame", "end_frame", "day_night", "place"])
        w.writerows(rows)
    show("범죄유형별 파일 수 (전체, 파일명 기준)", crime_all)
    show(f"{code} 파일이 들어 있는 zip (원천 영상 받을 때 같은 번호의 TS/VS zip을 받으면 됨)", code_by_zip)
    print(f"\n{code} 파일 {n_parsed}개를 열어서 분석했어요. 구간 목록 저장: {out}")
    show("주간/야간(Day_night)", day_night)
    show("촬영 장소(place)", places)
    show("키포인트", kp_frames)
    show("구간(block)별 구간 수", seg, (clips, frames), 29.97)


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4) or sys.argv[1] not in ("xml", "json"):
        print(__doc__)
        sys.exit(1)
    if not os.path.exists(sys.argv[2]):
        print(f"경로를 찾을 수 없어요: {sys.argv[2]}")
        print("현재 폴더:", os.getcwd())
        print("zip이 하위 폴더에 있으면 경로를 따옴표로 감싸서 전체를 적어주세요.")
        sys.exit(1)
    if sys.argv[1] == "xml":
        xml_stats(sys.argv[2])
    else:
        json_stats(sys.argv[2], sys.argv[3] if len(sys.argv) == 4 else "C021")
