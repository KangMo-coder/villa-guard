# 월담 영상 구간 라벨링 도구

AIHub '이상행동 CCTV 영상' 07.침입 zip에서 월담 클립을 골라내고, 넘는 동작 구간을 프레임 단위로 표시해 CSV로 저장합니다.
원본 xml에 넘기 행동 라벨이 빠진 클립(예: 05.zip PLACE08)을 보완하는 데 씁니다.

## 설치

```powershell
pip install opencv-python numpy
pip install imageio-ffmpeg        # downscale.py를 쓸 때만 (ffmpeg 포함)
```

## 실행 순서

```powershell
# 1) zip 구조 확인 (풀지 않음) → 필요한 장소만 풀기
python extract_clips.py C:\p_project\zips\05.zip --list
python extract_clips.py C:\p_project\zips\05.zip --keyword PLACE08 --out C:\p_project\place08

# 2) xml 라벨 요약: 클립별 fps, 총 프레임, 기존 행동 구간
python check_xml.py C:\p_project\place08

# 3) 구간 라벨링 (영상 창에서 h를 누르면 조작키 표시)
python label_tool.py --videos C:\p_project\place08 --out C:\p_project\place08_labels.csv --labeler 유나영

# (선택) 디스크가 부족하면 1080p 사본 만들기. 프레임 수·fps는 그대로이고 자동 검증
python downscale.py C:\p_project\place08 C:\p_project\place08_1080p
```

zip·영상·라벨 CSV는 레포 밖 폴더에 두고 커밋하지 않습니다.

## 출력 CSV

| 열 | 내용 |
|---|---|
| `video` | 영상 파일명 |
| `action` | 아래 action 값 표 참고 |
| `start_frame`, `end_frame` | 구간 시작·끝 프레임 (원본 영상 기준, 양끝 포함) |
| `start_sec`, `end_sec` | 프레임 ÷ 그 영상의 실제 fps |
| `labeler` | `--labeler` 값 |
| `note` | 구간 메모 (도구에서 `m`) |

- 예전 형식(`label` 열, `low_fence_climb`·`wall_climb`)도 읽어서 새 형식으로 바꿔 저장합니다.
- 이번 실행에서 열지 않은 영상의 행은 기존 `start_sec`·`end_sec`를 그대로 유지합니다.

### action 값

| 값 | 출처 | 쓰는 경우 |
|---|---|---|
| `climb_wall` | 공통 규약 (`docs/contracts.md` 4장, `WALL_CLIMBING`) | 담·벽을 넘는 동작 |
| `step_over` | 공통 규약 (`docs/contracts.md` 4장, `WALL_CLIMBING`) | 낮은 펜스·경계를 넘는 동작 |
| `pulling` | 공통 규약 4장 비고 (이벤트로 만들지 않음) | 대문을 당기거나 흔드는 동작. 오탐 방지용 '어려운 정상' 예시 |
| `walking` | AIHub 원본 xml 행동명 | 넘기 전후로 걷는 부분(아래 라벨 기준). 원본 xml 라벨을 옮겨 적을 때도 사용 |
| `normal` | 라벨링 보조값 | 오탐 테스트 촬영(COM-4)의 정상 귀가·통행 장면 같은 정상 예시. 침입 클립 안의 구간에는 쓰지 않음 |

## 라벨 기준

- **넘는 동작만** 표시합니다. 시작은 손이나 발이 경계에 처음 닿거나 다리를 들어 올리기 시작하는 프레임, 끝은 두 발이 안쪽 땅에 닿고 몸이 다시 서는 프레임입니다.
  - 줄·테이프 밑으로 숙여 통과하는 경우도 `step_over`로 표시합니다. 시작은 **손이나 머리가 줄 높이 아래로 내려가는 프레임**, 끝은 경계 안쪽에서 몸이 완전히 서는 프레임입니다.
  - '숙이기 시작'은 카메라 각도에 따라 보이는 시점이 달라서, 줄이라는 기준선을 쓰는 위 정의로 정했습니다(#15). 그 앞의 준비 동작이 필요하면 학습 코드에서 앞쪽 여유를 늘립니다.
- **담 넘기(`climb_wall`)**: 시작은 **손이나 발이 담에 처음 닿는 프레임**, 끝은 **담 안쪽에 착지한 뒤 몸이 다시 서는 프레임**입니다(#16 C안).
  - 도움닫기(담으로 다가오는 부분)는 구간에 넣지 않고 `note`에 남깁니다. 걷거나 달리는 자세가 월담으로 학습되는 것을 막고, 학습 코드에서 앞쪽 여유를 바꿔 가며 비교할 수 있게 하기 위해서입니다.
    - `runup_start`는 **담을 향해 마지막으로 출발한 프레임**입니다.
      - 뒤로 물러났다가 다시 가는 경우: 방향을 바꿔 출발하는 순간
      - 멈춰 있다가 가는 경우: 다시 움직이기 시작한 순간
      - 화면 밖에서 계속 걸어 들어온 경우: 화면에 처음 보인 프레임
    - 걷기인지 뛰기인지도 `runup=walk` 또는 `runup=run`으로 함께 적습니다. 예: `runup_start=1234;runup=walk`
    - 담 바로 앞에 서 있다가 넘으면 `note`는 비워 둡니다.
  - 원본 xml의 `climbwall` 구간은 도움닫기를 포함하므로 그대로 쓰지 않고 이 기준으로 다시 표시합니다(01.zip, 02~04.zip 모두).
- **대문 당기기(`pulling`)**: 시작은 **손이 대문에 처음 닿는 프레임**, 끝은 **마지막으로 손이 대문에서 떨어지는 프레임**입니다(#15).
  - 여러 번 당기고 흔드는 경우에도 나누지 않고 전체를 한 구간으로 잡습니다.
- 같은 장면을 여러 카메라로 찍은 경우, 카메라 간 경계 비교는 **카메라 시간 차이를 보정한 뒤** 합니다. 기준점은 두 카메라에서 같은 순간으로 보이는 프레임(예: 넘은 뒤 발이 땅에 닿는 순간)으로 잡습니다.
- **넘기 전후로 걷는 부분은 `walking`**으로 표시합니다(10/29 변경). 같은 클립 안에서 '걸어오는 장면'과 '넘는 장면'을 비교해, 모델이 배경이 아니라 동작으로 구분하게 하기 위해서입니다.
  - 방향은 상관없이(다가옴·옆으로 이동·되돌아감·넘은 뒤 걸어 들어감) 평범하게 걷는 동안이면 표시합니다. 서 있기, 숙이기·줄 잡기 같은 준비 동작, 뛰기, 화면 밖이거나 너무 작게 보이는 부분은 넣지 않습니다.
  - 넘기 구간 바로 앞뒤에 붙여도 됩니다. 경계에 걸친 48프레임 구간은 80% 기준으로 자동으로 빠집니다.
  - 화면에 여러 명이 있으면 넘는 사람만 표시합니다(포즈 추출이 한 사람만 따라감).
  - **`climb_wall` 도움닫기는 `walking`으로 표시하지 않고** 위처럼 `note`의 `runup_start`만 남깁니다. `walking`으로 하면 짧은 월담 '통째로 포함' 규칙(`--contain-positive`)에서 빠지기 때문입니다.
  - 이전 기준(넘은 뒤 걷기는 라벨 없음)으로 만든 PLACE01·PLACE03 CSV에는 `walking`이 없습니다.
- 앞뒤 여유가 필요하면 학습 코드에서 늘립니다.

## 라벨 파일

| 파일 | 내용 |
|---|---|
| `labels_04.csv` | 04.zip 48클립 다시 표시 (AI-12, 10/30). 150-5·6·152-1~4 `pulling`(xml 누락·경계 오류·walking으로 잘못 붙은 것 수정, 152-2 cam01 summer climbwall→pulling), 151-1~6 `climb_wall` 24클립(성공 1회씩). walking은 146-x·PLACE08만 표시하므로 04.zip에는 없음. 151-x 실패한 시도 23구간(19클립)은 `note`에 `attempt=fail` (담에 닿은 순간~다시 바깥 땅에 섬, 시도 사이는 비움, #17 10/30, 11/7 추가) |
| `labels_place08.csv` | 05.zip PLACE08(153-1~6) 24클립 `step_over` 구간(유나영, AI-11 #15) + 넘기 전후 `walking` 64구간(유나영, AI-13 10/29. xml walking에서 넘기 구간을 뺀 초안을 확인·수정한 행은 `note`에 `src=xml;side=before/after`) + 152-6 cam01·cam02 spring·summer 4클립 `pulling` 구간(강원모) |
| `labels_01_place01.csv` | 01.zip PLACE01(145-1~6) 24클립 `climb_wall` 구간, C안 재표시 (AI-12, #16). 도움닫기 없음. cam02 일부는 담 뒤에서 일어서는 모습이 가려져 끝을 보이는 범위까지만 잡음(`note`에 표시) |
| `labels_02_place03.csv` | 02.zip PLACE03(147-1~6) 24클립 `climb_wall` 구간, C안 재표시 (AI-12, #16). 도움닫기는 `note`에 `runup_start`·`runup` |
| `xml_segments_outsidedoor_01.csv` 등 | `ai/tools/count_labels.py xml`로 만든 AIHub xml 구간 목록(01: PLACE01 145·146-x, 02: PLACE03 147·148-x, 05: PLACE08 153-x). `extract_pose.py --segments`로 넣으면 다시 표시하지 않은 영상의 `walking`이 음성으로 쓰임. `xml` 열은 파일명만 남김. `.gitignore`의 `segments*.csv`에 걸리지 않게 `xml_` 접두어를 붙임 |
| `exclude_clips.csv` | 포즈 추출에서 뺄 영상 목록(열: `video, reason`). `extract_pose.py --exclude-clips`로 넣음. 추적 오류 등 사유를 함께 적음 (#17) |
| `place08_cam_offsets.csv` | PLACE08 cam01·cam02 시간 차이 11쌍. 기준점은 넘은 뒤 발이 땅에 닿는 순간, `offset_frames` = cam02 − cam01 (29.97fps). cam 쌍을 같이 쓸 때 cam02 프레임에서 이 값을 빼면 cam01 시간이 됩니다 |

## 조작키

| 키 | 동작 | 키 | 동작 |
|---|---|---|---|
| ← → (a d) | 1프레임 이동 | ↑ ↓ (w s) | 10프레임 이동 |
| space | 재생 / 정지 | [ ] | 재생 속도 0.25x ~ 4x |
| i / o | 구간 시작 / 끝 | Enter | 구간 저장 (같은 action의 겹치는 구간은 덮어씀) |
| 1 ~ 9 | action 선택 | m | 현재 구간 메모 입력·수정 |
| x | 현재 구간 삭제 | u | 이번 실행에서 추가한 마지막 구간 되돌리기 |
| n / p | 다음 / 이전 영상 | q, ESC | 종료 |

### 메모 수정 (`m`)

메모를 고칠 구간 안으로 이동해 `m`을 누르고 터미널에 입력합니다. 메모는 `;`로 항목을 나눕니다.

| 입력 | 결과 (기존 메모 `runup_start=1234;runup=walk`) |
|---|---|
| Enter만 | 그대로 유지 |
| `runup=run` | 그 항목만 바꿈 → `runup_start=1234;runup=run` |
| `runup_start=1250` | → `runup_start=1250;runup=walk` |
| `runup=` | 그 항목 삭제 → `runup_start=1234` |
| `+두 번 시도` | 뒤에 이어 붙임 → `runup_start=1234;runup=walk;두 번 시도` |
| `-` | 전체 삭제 |
| 그 밖의 입력 | 전체 교체 |

구간을 다시 표시하면 **같은 action이고 겹치는 기존 구간은 새 구간으로 바뀝니다** (기존 메모는 이어받음, `u`로 되돌리면 기존 구간이 돌아옴). 둘 다 남기려면 `--keep-overlap`으로 실행합니다. 타임라인을 클릭하면 그 위치로 이동합니다. Caps Lock이 켜져 있어도 같게 동작하지만, 한글 입력 상태에서는 키가 먹지 않으니 영문으로 바꾸세요. 구간을 저장·삭제할 때마다 CSV에 바로 기록됩니다.

## COM-8 두 명 판정 합치기 (`merge_judgments.py`)

라벨러 A는 label_tool로 구간을 찍고(`--actions normal,intrusion_attempt`), 라벨러 B는 영상만 보고 클립마다 정상·침입·애매를 적어요. 두 판정이 같고 장면 ID와도 같은 클립만 학습에 쓰고, 갈리면 애매로 둬요(D-17).

파일 이름은 `COM8_<문>_<장면>_<조명>_<회차>.mp4`이고 문 ID는 영문 대문자 + 숫자예요(D01, P5, H1, H2 …). 문이 다르면 ID도 달라야 해요.

```
# B용 판정표 (judge 칸에 normal / intrusion_attempt / ambiguous, 또는 정상 / 침입 / 애매)
python ai/labeling/merge_judgments.py sheet --videos COM8/raw/D01 --labeler 강원모 --out judge_D01_강원모.csv
# 합치기 → clips.csv, labels_train.csv, summary.md (일치율·카파·제외 사유·계획 대비 촬영 수)
python ai/labeling/merge_judgments.py merge --segments labels_com8_D01.csv --judgments judge_D01_강원모.csv --out com8_merged
```

테스트: `python -m unittest ai/labeling/tests/test_merge_judgments.py -v`
