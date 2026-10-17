"""
이상행동 CCTV(AIHub) xml 라벨을 클립마다 한 줄씩 요약
영상을 열기 전에 사건 구간과 기존 행동 라벨을 확인하는 용도

사용법
  python check_xml.py C:\\p_project\\place08
"""
import argparse
import glob
import os
import xml.etree.ElementTree as ET


def main():
    ap = argparse.ArgumentParser(description="xml 라벨 요약")
    ap.add_argument("folder", help="xml이 있는 폴더 (하위 폴더 포함)")
    args = ap.parse_args()

    files = sorted(glob.glob(os.path.join(args.folder, "**", "*.xml"), recursive=True))
    print(f"xml {len(files)}개\n")
    for x in files:
        r = ET.parse(x).getroot()
        acts = [(a.findtext("actionname"), a.findtext("frame/start"), a.findtext("frame/end"))
                for a in r.iter("action")]
        print(r.findtext("filename"), r.findtext("header/fps"), r.findtext("header/frames"),
              acts or "행동 라벨 없음")


if __name__ == "__main__":
    main()
