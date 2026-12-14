#!/usr/bin/env python3
"""
구간 라벨링 도구 (AI-9)
영상의 프레임을 하나씩 넘기며 행동 구간(시작~끝 프레임)을 표시하고 CSV로 저장합니다.

사용법
  python label_tool.py --videos ./data/PLACE08 --out place08_labels.csv --labeler 유나영
  python label_tool.py --videos ./data --pattern "*PLACE08*" --out place08_labels.csv --labeler 유나영
  python label_tool.py --videos clip01.mp4 --actions climb_wall,step_over,pulling,walking,normal

CSV 열: video, action, start_frame, end_frame, start_sec, end_sec, labeler, note
  - start_sec / end_sec 는 각 영상의 실제 fps로 계산합니다.
  - 이번 실행에 포함되지 않은 영상의 행은 기존 값을 그대로 유지합니다.
  - 예전 형식(label 열, low_fence_climb / wall_climb)도 읽어서 새 형식으로 바꿔 저장합니다.

조작키 (창 위에서 h를 누르면 화면에도 표시)
  ← / → (a / d)   1프레임 이동          ↑ / ↓ (w / s)   10프레임 이동
  space           재생 / 정지            타임라인 클릭    해당 위치로 이동
  [ / ]           재생 속도 낮추기 / 높이기 (0.25x ~ 4x)
  i / o           구간 시작 / 끝 표시      c               표시 지우기
  1 ~ 9           라벨 선택              Enter           구간 저장 (같은 action의 겹치는 구간은 덮어씀)
  x               현재 프레임이 속한 구간 삭제   u        이번 실행에서 추가한 마지막 구간 되돌리기
  m               현재 프레임이 속한 구간에 메모(note) 입력 — 터미널 창에서 입력 후 Enter
                  기존 메모 수정: key=value만 입력하면 그 항목만 바꾸거나 추가 (예: runup=run),
                  key= 는 그 항목 삭제, +내용 은 뒤에 이어 붙이기, - 는 전체 삭제, 그 외 입력은 전체 교체
  n / p           다음 / 이전 영상        q / ESC         종료
Caps Lock이 켜져 있어도 같은 키로 동작합니다. 한글 입력 상태에서는 키가 안 먹으니 영문으로 바꾸세요.
구간을 추가·삭제할 때마다 CSV에 바로 저장됩니다. 같은 CSV로 다시 실행하면 이어서 작업할 수 있습니다.
"""
import argparse
import csv
import glob
import os
import sys
import time
from collections import OrderedDict

import cv2
import numpy as np

VIDEO_EXT = (".mp4", ".avi", ".mov", ".mkv", ".wmv")
DEFAULT_ACTIONS = ["climb_wall", "step_over", "pulling", "walking", "normal"]
# 예전 버전 라벨 이름 → 공통 규약 이름
LEGACY_ACTIONS = {"low_fence_climb": "step_over", "wall_climb": "climb_wall"}
COLORS = [(0, 200, 255), (60, 60, 255), (255, 140, 0), (0, 200, 0), (255, 0, 255),
          (255, 255, 0), (150, 150, 255), (0, 140, 140), (200, 200, 200)]
CSV_FIELDS = ["video", "action", "start_frame", "end_frame", "start_sec", "end_sec", "labeler", "note"]

# OS마다 화살표 키 코드가 달라서 모두 등록 (waitKeyEx 기준: Windows / Linux / macOS).
# 81~84는 waitKey 하위 8비트 값인데 대문자 Q R S T와 겹쳐서 넣지 않는다.
KEY_LEFT = {2424832, 65361, 63234, ord("a")}
KEY_RIGHT = {2555904, 65363, 63235, ord("d")}
KEY_UP = {2490368, 65362, 63232, ord("w")}
KEY_DOWN = {2621440, 65364, 63233, ord("s")}
KEY_ENTER = {13, 10}
KEY_QUIT = {27, ord("q")}

WIN = "label_tool"
TIMELINE_H = 36


class FrameReader:
    """영상에서 원하는 프레임을 읽는다. 최근 프레임은 캐시에 두어 뒤로 가기도 빠르게."""

    def __init__(self, path, max_width=1280, cache_size=100, use_hw=True):
        # 가능하면 GPU 디코딩 (4K 영상 재생이 빨라짐). 열리지만 첫 프레임을 못 읽는 경우가 있어
        # (예: Windows에서 HEVC 하드웨어 디코딩 실패) 첫 프레임까지 읽어 보고 안 되면 일반 방식으로
        self.cap = None
        for hw in ([True, False] if use_hw else [False]):
            cap = self._open(path, hw)
            if cap is None:
                continue
            ok, _ = cap.read()
            if ok:
                cap.set(cv2.CAP_PROP_POS_FRAMES, 0)
                self.cap = cap
                break
            cap.release()
            if hw:
                print(f"GPU 디코딩 실패 → 일반 디코딩으로 다시 엽니다: {os.path.basename(path)}")
        if self.cap is None:
            raise IOError(f"영상을 열 수 없습니다: {path}")
        self.n = int(self.cap.get(cv2.CAP_PROP_FRAME_COUNT))
        self.fps = self.cap.get(cv2.CAP_PROP_FPS) or 30.0
        w = self.cap.get(cv2.CAP_PROP_FRAME_WIDTH)
        self.scale = min(1.0, max_width / w) if w else 1.0
        self.next_idx = 0
        self.cache = OrderedDict()
        self.cache_size = cache_size

    @staticmethod
    def _open(path, hw):
        try:
            if hw:
                cap = cv2.VideoCapture(path, cv2.CAP_FFMPEG,
                                       [cv2.CAP_PROP_HW_ACCELERATION, cv2.VIDEO_ACCELERATION_ANY])
            else:
                cap = cv2.VideoCapture(path)
        except Exception:
            return None
        return cap if cap.isOpened() else None

    def get(self, i):
        i = max(0, min(i, self.n - 1))
        if i in self.cache:
            self.cache.move_to_end(i)
            return i, self.cache[i]
        if i != self.next_idx:
            gap = i - self.next_idx
            if 0 < gap <= 30:  # 조금 앞이면 grab으로 건너뛰기 (seek보다 정확하고 빠름)
                for _ in range(gap):
                    self.cap.grab()
            else:
                self.cap.set(cv2.CAP_PROP_POS_FRAMES, i)
        ok, frame = self.cap.read()
        if not ok:
            # 메타데이터의 프레임 수가 실제보다 큰 경우: 실제 끝으로 보정
            if i > 0:
                self.n = i
                self.next_idx = -1
                return self.get(i - 1)
            raise IOError("첫 프레임을 읽을 수 없습니다")
        self.next_idx = i + 1
        if self.scale < 1.0:
            frame = cv2.resize(frame, None, fx=self.scale, fy=self.scale,
                               interpolation=cv2.INTER_AREA)
        self.cache[i] = frame
        if len(self.cache) > self.cache_size:
            self.cache.popitem(last=False)
        return i, frame

    def release(self):
        self.cap.release()


def find_videos(src, pattern):
    if os.path.isfile(src):
        return [src]
    paths = glob.glob(os.path.join(src, "**", pattern), recursive=True)
    return sorted(p for p in paths if p.lower().endswith(VIDEO_EXT))


def load_csv(path):
    """CSV를 읽는다. 예전 형식(label 열)도 읽고, 기존 sec 값은 그대로 보관한다."""
    segs, renamed = {}, 0
    if not os.path.exists(path):
        return segs, renamed
    with open(path, newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            action = (r.get("action") or r.get("label") or "").strip()
            if action in LEGACY_ACTIONS:
                action, renamed = LEGACY_ACTIONS[action], renamed + 1
            segs.setdefault(r["video"], []).append({
                "start": int(r["start_frame"]), "end": int(r["end_frame"]), "action": action,
                "start_sec": r.get("start_sec", ""), "end_sec": r.get("end_sec", ""),
                "labeler": r.get("labeler", "") or "", "note": r.get("note", "") or ""})
    return segs, renamed


def save_csv(path, segs, fps_of):
    """fps를 아는 영상(이번 실행 목록에 있는 영상)은 sec를 다시 계산하고, 모르는 영상은 기존 값을 유지."""
    tmp = path + ".tmp"
    with open(tmp, "w", newline="", encoding="utf-8-sig") as f:  # utf-8-sig: 엑셀에서 한글 안 깨짐
        w = csv.DictWriter(f, fieldnames=CSV_FIELDS)
        w.writeheader()
        for video in sorted(segs):
            fps = fps_of(video)
            for s in sorted(segs[video], key=lambda s: s["start"]):
                if fps:
                    s["start_sec"], s["end_sec"] = f"{s['start'] / fps:.3f}", f"{s['end'] / fps:.3f}"
                w.writerow({"video": video, "action": s["action"],
                            "start_frame": s["start"], "end_frame": s["end"],
                            "start_sec": s["start_sec"], "end_sec": s["end_sec"],
                            "labeler": s["labeler"], "note": s["note"]})
    os.replace(tmp, path)  # 저장 중 꺼져도 기존 파일이 깨지지 않게


def edit_note(old, text):
    """메모 입력 규칙. 메모는 'runup_start=1234;runup=walk'처럼 ;로 항목을 나눈다.
    ''         → 그대로 유지
    '-'        → 전체 삭제
    '+내용'    → 기존 메모 뒤에 ;로 이어 붙임
    'k=v;k2=v2'처럼 모든 항목이 key=value → 같은 key는 값만 바꾸고 없는 key는 추가, 'k='는 그 항목 삭제
    그 밖의 입력 → 전체 교체
    """
    text = text.replace("\n", " ").strip()
    if not text:
        return old
    if text == "-":
        return ""
    parts_old = [x.strip() for x in old.split(";") if x.strip()]
    if text.startswith("+"):
        add = text[1:].strip()
        return ";".join(parts_old + ([add] if add else []))
    parts_new = [x.strip() for x in text.split(";") if x.strip()]
    if parts_new and all("=" in x for x in parts_new):
        result = list(parts_old)
        for item in parts_new:
            key, val = (t.strip() for t in item.split("=", 1))
            idx = next((j for j, x in enumerate(result) if x.split("=", 1)[0].strip() == key and "=" in x), None)
            if idx is None:
                if val:
                    result.append(f"{key}={val}")
            elif val:
                result[idx] = f"{key}={val}"
            else:
                result.pop(idx)
        return ";".join(result)
    return text


def color_of(label, labels):
    return COLORS[labels.index(label) % len(COLORS)] if label in labels else (128, 128, 128)


def put(img, text, org, scale=0.55, color=(255, 255, 255)):
    cv2.putText(img, text, org, cv2.FONT_HERSHEY_SIMPLEX, scale, (0, 0, 0), 3, cv2.LINE_AA)
    cv2.putText(img, text, org, cv2.FONT_HERSHEY_SIMPLEX, scale, color, 1, cv2.LINE_AA)


def render(frame, st, labels):
    """현재 상태(st)를 그려서 화면에 띄울 이미지를 만든다."""
    img = frame.copy()
    h, w = img.shape[:2]
    i, n, fps = st["i"], st["n"], st["fps"]

    # 현재 프레임이 저장된 구간 안이면 테두리 표시
    inside = [s for s in st["segs"] if s["start"] <= i <= s["end"]]
    if inside:
        cv2.rectangle(img, (0, 0), (w - 1, h - 1), color_of(inside[-1]["action"], labels), 6)

    cv2.rectangle(img, (0, 0), (w, 58), (0, 0, 0), -1)
    put(img, f"[{st['vi'] + 1}/{st['nv']}] {st['name']}", (8, 20))
    status = f"frame {i}/{n - 1}  {i / fps:6.2f}s  x{st['speed']:g}"
    if st["playing"]:
        status += "  PLAY"
    put(img, status, (8, 45))
    cur = labels[st["label_idx"]]
    put(img, f"action [{st['label_idx'] + 1}] {cur}", (w - 330, 20), color=color_of(cur, labels))
    marks = f"IN={st['mark_in'] if st['mark_in'] is not None else '-'}  " \
            f"OUT={st['mark_out'] if st['mark_out'] is not None else '-'}"
    put(img, marks, (w - 330, 45), color=(0, 255, 255))
    if inside:
        text = "IN SEGMENT: " + ", ".join(s["action"] for s in inside)
        if inside[-1]["note"]:
            text += f"  (note: {inside[-1]['note'][:40]})"
        put(img, text, (8, h - 12), color=color_of(inside[-1]["action"], labels))
    if st["msg"]:
        put(img, st["msg"], (8, 80), scale=0.65, color=(0, 255, 255))
    if st["help"]:
        lines = ["<- -> / a d : 1 frame     up down / w s : 10 frames",
                 "space : play/pause        click timeline : jump",
                 "[ / ] : speed down / up (0.25x - 4x)",
                 "i / o : mark IN / OUT     c : clear marks",
                 "1-9 : select action       Enter : save (replaces overlap)",
                 "x : delete segment here   u : undo last added (this run)",
                 "m : add/edit note for segment here (type in terminal)",
                 "n / p : next / prev video q / ESC : quit"]
        lines += [f"  {k + 1}: {lb}" for k, lb in enumerate(labels)]
        y0 = 110
        cv2.rectangle(img, (0, y0 - 22), (480, y0 + 22 * len(lines)), (40, 40, 40), -1)
        for k, line in enumerate(lines):
            put(img, line, (10, y0 + 22 * k), scale=0.5)

    # 타임라인: 저장된 구간(색), 표시 중인 구간(노랑), 현재 위치(흰 선)
    bar = np.full((TIMELINE_H, w, 3), 50, np.uint8)
    xpos = lambda f: int(f / max(n - 1, 1) * (w - 1))
    for s in st["segs"]:
        cv2.rectangle(bar, (xpos(s["start"]), 6), (max(xpos(s["end"]), xpos(s["start"]) + 1), TIMELINE_H - 6),
                      color_of(s["action"], labels), -1)
    if st["mark_in"] is not None:
        a = st["mark_in"]
        b = st["mark_out"] if st["mark_out"] is not None else i
        cv2.rectangle(bar, (xpos(min(a, b)), 0), (xpos(max(a, b)), 5), (0, 255, 255), -1)
    cv2.line(bar, (xpos(i), 0), (xpos(i), TIMELINE_H), (255, 255, 255), 2)
    return np.vstack([img, bar])


def main():
    ap = argparse.ArgumentParser(description="프레임 단위 구간 라벨링 도구")
    ap.add_argument("--videos", required=True, help="영상 파일 또는 폴더 (하위 폴더까지 검색)")
    ap.add_argument("--pattern", default="*", help='파일명 필터, 예: "*PLACE08*"')
    ap.add_argument("--out", default="labels.csv", help="저장할 CSV 경로")
    ap.add_argument("--actions", "--labels", dest="actions", default=",".join(DEFAULT_ACTIONS),
                    help="쉼표로 구분, 최대 9개 (영문). 기본: " + ",".join(DEFAULT_ACTIONS))
    ap.add_argument("--keep-overlap", action="store_true",
                    help="새 구간을 저장할 때 겹치는 같은 action 구간을 덮어쓰지 않고 둘 다 남김")
    ap.add_argument("--labeler", default="", help="작업자 이름. 새로 저장하는 구간의 labeler 열에 들어감")
    ap.add_argument("--no-hw", action="store_true", help="GPU 디코딩을 쓰지 않음 (HEVC 영상이 안 열리거나 화면이 깨질 때)")
    ap.add_argument("--max-width", type=int, default=1280, help="화면 표시 최대 너비 (4K 영상이면 축소)")
    args = ap.parse_args()

    labels = [s.strip() for s in args.actions.split(",") if s.strip()][:9]
    videos = find_videos(args.videos, args.pattern)
    if not videos:
        sys.exit(f"영상이 없습니다: {args.videos} (pattern={args.pattern})")
    # CSV는 파일명으로 영상을 구분하므로, 다른 폴더에 같은 파일명이 있으면 라벨이 섞인다
    names = [os.path.basename(v) for v in videos]
    dups = sorted({n for n in names if names.count(n) > 1})
    if dups:
        sys.exit(f"같은 파일명이 여러 폴더에 있습니다: {dups[:5]}"
                 f"{' 외 ' + str(len(dups) - 5) + '개' if len(dups) > 5 else ''}. "
                 "--videos 범위를 좁히거나 --pattern으로 나눠서 실행하세요.")
    print(f"영상 {len(videos)}개, action: {labels}, 저장: {args.out}")
    if not args.labeler:
        print("※ --labeler 가 비어 있습니다. 새 구간의 labeler 열이 빈칸으로 저장됩니다.")

    all_segs, renamed = load_csv(args.out)
    if renamed:
        print(f"예전 라벨 이름 {renamed}건을 공통 규약 이름으로 바꿨습니다 "
              f"({', '.join(f'{a}→{b}' for a, b in LEGACY_ACTIONS.items())})")
    paths = {os.path.basename(v): v for v in videos}
    fps_map = {}

    def fps_of(name):
        """이번 실행 목록에 있는 영상만 실제 fps를 읽는다. 목록 밖 영상은 None → 기존 sec 유지."""
        if name not in fps_map:
            fps = None
            if name in paths:
                cap = cv2.VideoCapture(paths[name])
                fps = cap.get(cv2.CAP_PROP_FPS) or None
                cap.release()
            fps_map[name] = fps
        return fps_map[name]
    added = []  # 이번 실행에서 추가한 구간 (영상 이름, 구간) — u 되돌리기용
    st = {"vi": 0, "nv": len(videos), "label_idx": 0, "help": True, "msg": "", "msg_ttl": 0,
          "speed": 1.0}
    speeds = [0.25, 0.5, 1.0, 2.0, 4.0]
    # 재생은 실제 시계 기준으로 맞춘다: 디코딩이 느려도 영상 속도는 정상, 대신 프레임을 건너뜀
    play = {"t0": 0.0, "f0": 0}

    def start_play():
        play["t0"], play["f0"] = time.perf_counter(), st["i"]
    click = {"x": None}

    def on_mouse(event, x, y, flags, param):
        if event == cv2.EVENT_LBUTTONDOWN and y >= param["h"]:
            click["x"] = x

    def open_video(vi):
        r = FrameReader(videos[vi], args.max_width, use_hw=not args.no_hw)
        name = os.path.basename(videos[vi])
        fps_map[name] = r.fps
        all_segs.setdefault(name, [])
        st.update(vi=vi, name=name, i=0, n=r.n, fps=r.fps, playing=False,
                  mark_in=None, mark_out=None, segs=all_segs[name])
        return r

    def say(text):
        st["msg"], st["msg_ttl"] = text, 60

    def save():
        save_csv(args.out, {k: v for k, v in all_segs.items() if v}, fps_of)

    reader = open_video(0)
    cv2.namedWindow(WIN, cv2.WINDOW_AUTOSIZE)
    mouse_param = {"h": 0}
    cv2.setMouseCallback(WIN, on_mouse, mouse_param)

    while True:
        st["i"], frame = reader.get(st["i"])
        st["n"] = reader.n
        mouse_param["h"] = frame.shape[0]
        cv2.imshow(WIN, render(frame, st, labels))
        if st["msg_ttl"] > 0:
            st["msg_ttl"] -= 1
            if st["msg_ttl"] == 0:
                st["msg"] = ""

        k = cv2.waitKeyEx(1 if st["playing"] else 30)
        if cv2.getWindowProperty(WIN, cv2.WND_PROP_VISIBLE) < 1:
            break
        if click["x"] is not None:
            st["i"] = round(click["x"] / max(frame.shape[1] - 1, 1) * (st["n"] - 1))
            click["x"] = None
            if st["playing"]:
                start_play()
            continue
        if k == -1:
            if st["playing"]:
                elapsed = time.perf_counter() - play["t0"]
                target = play["f0"] + int(elapsed * st["fps"] * st["speed"])
                if target >= st["n"] - 1:
                    st["i"], st["playing"] = st["n"] - 1, False
                elif target > st["i"]:
                    st["i"] = target
                else:  # 아직 다음 프레임 시각이 안 됨
                    wait = (st["i"] + 1 - play["f0"]) / (st["fps"] * st["speed"]) - elapsed
                    if wait > 0.002:
                        time.sleep(min(wait, 0.05))
            continue

        if ord("A") <= k <= ord("Z"):  # Caps Lock / Shift 상태여도 같은 동작
            k += 32
        i = st["i"]
        if k in KEY_QUIT:
            break
        elif k in KEY_LEFT:
            st["i"] -= 1; st["playing"] = False
        elif k in KEY_RIGHT:
            st["i"] += 1; st["playing"] = False
        elif k in KEY_UP:
            st["i"] += 10; st["playing"] = False
        elif k in KEY_DOWN:
            st["i"] -= 10; st["playing"] = False
        elif k == ord(" "):
            st["playing"] = not st["playing"]
            if st["playing"]:
                if st["i"] >= st["n"] - 1:
                    st["i"] = 0
                start_play()
        elif k in (ord("["), ord("]")):
            idx = speeds.index(st["speed"]) + (1 if k == ord("]") else -1)
            st["speed"] = speeds[max(0, min(idx, len(speeds) - 1))]
            if st["playing"]:
                start_play()
            say(f"speed x{st['speed']:g}")
        elif k == ord("h"):
            st["help"] = not st["help"]
        elif ord("1") <= k <= ord("9") and k - ord("1") < len(labels):
            st["label_idx"] = k - ord("1")
            say(f"action: {labels[st['label_idx']]}")
        elif k == ord("i"):
            st["mark_in"] = i; say(f"IN = {i}")
        elif k == ord("o"):
            st["mark_out"] = i; say(f"OUT = {i}")
        elif k == ord("c"):
            st["mark_in"] = st["mark_out"] = None; say("marks cleared")
        elif k in KEY_ENTER:
            if st["mark_in"] is None:
                say("press i to mark IN first")
            else:
                end = st["mark_out"] if st["mark_out"] is not None else i
                a, b = sorted((st["mark_in"], end))
                lb = labels[st["label_idx"]]
                # 같은 action이고 겹치는 기존 구간은 새 구간으로 덮어쓴다 (--keep-overlap이면 그대로 둠)
                replaced = [] if args.keep_overlap else [
                    s for s in st["segs"] if s["action"] == lb and s["start"] <= b and a <= s["end"]]
                note = next((s["note"] for s in replaced if s["note"]), "")  # 기존 메모는 이어받음
                st["segs"][:] = [s for s in st["segs"] if not any(s is r for r in replaced)]
                seg = {"start": a, "end": b, "action": lb, "start_sec": "", "end_sec": "",
                       "labeler": args.labeler, "note": note}
                st["segs"].append(seg)
                added.append((st["name"], seg, replaced))
                save()
                st["mark_in"] = st["mark_out"] = None
                msg = f"saved {lb} [{a}-{b}] ({(b - a + 1) / st['fps']:.1f}s)"
                if replaced:
                    msg += " replaced " + ", ".join(f"[{r['start']}-{r['end']}]" for r in replaced)
                say(msg)
        elif k == ord("u"):
            # 이번 실행에서 추가한 구간만 되돌린다 (CSV에서 불러온 이전 작업분은 건드리지 않음)
            undone = None
            while added and undone is None:
                name, seg, replaced = added.pop()
                segs = all_segs.get(name, [])
                if any(s is seg for s in segs):  # x로 이미 지운 구간은 건너뜀
                    segs[:] = [s for s in segs if s is not seg] + replaced  # 덮어쓴 구간은 되살림
                    undone = (name, seg, replaced)
            if undone:
                save()
                name, s, replaced = undone
                where = "" if name == st["name"] else f" in {name}"
                back = (" restored " + ", ".join(f"[{r['start']}-{r['end']}]" for r in replaced)) if replaced else ""
                say(f"undo {s['action']} [{s['start']}-{s['end']}]{where}{back}")
            else:
                say("nothing to undo in this session")
        elif k == ord("x"):
            hit = [s for s in st["segs"] if s["start"] <= i <= s["end"]]
            if hit:
                st["segs"].remove(hit[-1]); save()
                say(f"deleted {hit[-1]['action']} [{hit[-1]['start']}-{hit[-1]['end']}]")
        elif k == ord("m"):
            hit = [s for s in st["segs"] if s["start"] <= i <= s["end"]]
            if not hit:
                say("no segment here - move into a saved segment first")
            else:
                s = hit[-1]
                st["playing"] = False
                print(f"\n[{st['name']}] {s['action']} [{s['start']}-{s['end']}] 현재 메모: {s['note'] or '(없음)'}")
                print("  Enter=유지 | key=value=그 항목만 수정·추가 (예: runup=run) | key= 항목 삭제 | +내용=이어 붙이기 | -=전체 삭제 | 그 외=전체 교체")
                try:
                    text = input("메모: ")
                except EOFError:
                    text = ""
                before = s["note"]
                s["note"] = edit_note(before, text)
                if s["note"] != before:
                    save()
                    print(f"  → {s['note'] or '(없음)'}")
                say(f"note: {s['note']}" if s["note"] else "note empty")
        elif k in (ord("n"), ord("p")):
            vi = st["vi"] + (1 if k == ord("n") else -1)
            if 0 <= vi < len(videos):
                reader.release()
                reader = open_video(vi)
            else:
                say("no more videos")

    reader.release()
    cv2.destroyAllWindows()
    save()
    counts = {}
    for segs in all_segs.values():
        for s in segs:
            counts[s["action"]] = counts.get(s["action"], 0) + 1
    print(f"저장 완료: {args.out}  구간 수: {counts or 0}")


if __name__ == "__main__":
    main()
