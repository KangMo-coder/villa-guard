#!/usr/bin/env python3
r"""
큰 zip에서 원하는 클립만 골라 풀기 (전체 압축 해제 없이)

사용법
  python extract_clips.py 05.zip --list                  # zip 안 구조 미리보기 (풀지 않음)
  python extract_clips.py 05.zip --keyword PLACE08       # PLACE08 파일만 ./PLACE08 폴더에 풀기
  python extract_clips.py 05.zip --keyword PLACE08 --out C:\data\place08
"""
import argparse
import os
import shutil
import sys
import zipfile


def real_name(info):
    """한국어 Windows에서 만든 zip은 파일명이 cp949라 깨져 보이므로 복원한다."""
    if info.flag_bits & 0x800:  # UTF-8로 저장된 이름
        return info.filename
    try:
        return info.filename.encode("cp437").decode("cp949")
    except (UnicodeEncodeError, UnicodeDecodeError):
        return info.filename


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("zip")
    ap.add_argument("--keyword", help="파일 경로에 이 문자열이 들어간 것만 (대소문자 무시)")
    ap.add_argument("--out", help="풀 폴더 (기본: 키워드 이름)")
    ap.add_argument("--list", action="store_true", help="풀지 않고 구조만 보기")
    args = ap.parse_args()

    with zipfile.ZipFile(args.zip) as z:
        infos = [i for i in z.infolist() if not i.is_dir()]

        if args.list:
            folders = {}
            for i in infos:
                d = os.path.dirname(real_name(i)) or "(최상위)"
                folders.setdefault(d, [0, 0])
                folders[d][0] += 1
                folders[d][1] += i.file_size
            print(f"파일 {len(infos)}개, 풀면 {sum(i.file_size for i in infos) / 1e9:.1f} GB")
            for d, (n, size) in sorted(folders.items()):
                print(f"  {d}  — {n}개, {size / 1e9:.2f} GB")
            return

        if not args.keyword:
            sys.exit("--keyword 또는 --list 중 하나를 지정하세요")

        kw = args.keyword.lower()
        picked = [i for i in infos if kw in real_name(i).lower()]
        if not picked:
            sys.exit(f"'{args.keyword}'가 들어간 파일이 없습니다. --list로 구조를 먼저 확인하세요.")

        out = args.out or args.keyword
        os.makedirs(out, exist_ok=True)
        total = sum(i.file_size for i in picked)
        print(f"{len(picked)}개 파일, {total / 1e9:.2f} GB → {out}")
        free = shutil.disk_usage(out).free
        if free < total * 1.05:
            sys.exit(f"디스크 공간 부족: 필요 {total / 1e9:.2f} GB, 남음 {free / 1e9:.2f} GB")

        written, skipped = [], []
        for k, i in enumerate(picked, 1):
            full = real_name(i)
            name = os.path.basename(full)  # 폴더 구조 없이 한곳에 모음
            path = os.path.join(out, name)
            if name in written:  # 이번 실행에서 같은 이름을 이미 풀었음 → 덮어쓰지 않음
                skipped.append(full)
                print(f"  [{k}/{len(picked)}] 건너뜀 (같은 파일명이 다른 폴더에 있음): {full}")
                continue
            if os.path.exists(path):
                same = os.path.getsize(path) == i.file_size
                skipped.append(full)
                print(f"  [{k}/{len(picked)}] 건너뜀 ({'이미 풀려 있음' if same else '같은 이름의 다른 파일이 있음'}): {name}")
                continue
            with z.open(i) as src, open(path, "wb") as dst:
                shutil.copyfileobj(src, dst, 1024 * 1024)
            written.append(name)
            print(f"  [{k}/{len(picked)}] {name}  ({i.file_size / 1e6:.0f} MB)")

    mp4 = sum(1 for n in written if n.lower().endswith(".mp4"))
    xml = sum(1 for n in written if n.lower().endswith(".xml"))
    print(f"완료: mp4 {mp4}개, xml {xml}개 풀기" + (f", {len(skipped)}개 건너뜀 (위 목록 확인)" if skipped else ""))


if __name__ == "__main__":
    main()
