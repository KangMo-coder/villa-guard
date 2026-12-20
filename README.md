# villa-guard (문앞지킴)

AI 행동인식 기술을 이용한 다세대주택 침입 감지 알림 서비스 (가천대학교 P-실무프로젝트)

다세대주택 공용부 카메라 영상에서 사람의 관절(스켈레톤)을 추적해 **문 앞 침입 시도**를 감지하고, 해당 세대 주민에게 텔레그램으로 알립니다. 얼굴이나 원본 영상이 아니라 관절 좌표로 판단합니다.

```
카메라 영상 → 추론 워커(검출·추적 → 포즈 → 행동 분류 → 경보 규칙) → 백엔드(감시영역 → 세대 라우팅)
  → 주민: 텔레그램 알림 + 주민 웹(이벤트 확인, 상황 응답, 오탐 신고)
  → 운영자 웹(감시영역·세대 설정, 이벤트 조회, 오탐 신고 판정)
```

## 최종 범위 (12/20)

| 구분 | 내용 |
|---|---|
| 감지 | 문 앞 침입 시도. 2층 양방향 GRU `unified-gru-com8-1201`, 체류 규칙(최근 14초 중 40%, 확률 0.5), 주의 단계 10초 |
| 알림 | 텔레그램 봇. 같은 영역·등급은 5분 안에 다시 보내지 않음 |
| 주민 | 알림 목록·이벤트 상세·클립, 상황 응답(정상·실제 의심·잘 모르겠음), 오탐 신고, 주의 알림 설정 |
| 운영자 | 감시영역·도어락 위치·세대 매핑, 이벤트 조회, 오탐 신고 판정, 실제 의심 응답 알림 |
| 제외 | 월담 감지(D-03, 12/12), 반복 이벤트 분석(D-15), HTTPS |

시연은 녹화 영상의 추론 결과를 실제 속도로 재생하는 방식(재생 모드)으로 했습니다. 실시간 카메라 스트림 연결은 검증하지 않았습니다.

## 설치·실행

로컬에서 전체를 띄우는 순서입니다. 각 파트의 자세한 설정은 폴더별 README를 따릅니다.

| 순서 | 무엇 | 필요한 것 | 명령 (요약) | 자세히 |
|---|---|---|---|---|
| 1 | DB + 백엔드 | Docker, Java 21 | `cd backend` → `docker compose up -d` → `SPRING_PROFILES_ACTIVE=local ./gradlew bootRun` | [backend/README.md](backend/README.md) |
| 2 | 주민 웹 | Node.js 22 | `cd frontend/user` → `npm ci` → `npm run dev` | [frontend/user/README.md](frontend/user/README.md) |
| 3 | 운영자 웹 | Node.js 22 | `cd frontend/admin` → `npm install` → `cp .env.example .env` → `npm run dev` (주소는 `/admin/`) | [frontend/admin/README.md](frontend/admin/README.md) |
| 4 | 추론 워커 | Python, (실시간 모드는) NVIDIA GPU | 아래 참고 | [inference/README.md](inference/README.md) |

```powershell
# 4) 추론 워커 (레포 루트, PowerShell)
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install numpy pyyaml requests opencv-python torch     # 실시간 모드는 ultralytics도
$env:WORKER_API_KEY = "<백엔드의 워커 키>"                  # 레포·채팅에 넣지 않기

# 재생 모드 (GPU·모델 없이): 미리 만든 windows.csv를 실제 속도로 재생하며 이벤트를 보냄
python inference/worker.py --backend http://localhost:8080 --camera-id cam-01 `
  --replay-windows <windows.csv> --video <영상.mp4>

# 실시간 모드 (GPU, 모델 파일 필요): 영상을 CCTV처럼 읽으며 추론
python inference/worker.py --backend http://localhost:8080 --camera-id cam-01 --video <영상.mp4>
```

- 백엔드 `local` 프로필은 개발용 기본값(DB, JWT 키, 워커 키 등)으로 뜨고, 시드 계정(운영자 1, 주민 4)이 들어갑니다. 계정 목록은 [backend/README.md](backend/README.md)의 '시드'에 있습니다.
- 주민·운영자 웹은 개발 서버에서 `/api`를 `http://localhost:8080`으로 넘깁니다. 백엔드 없이 화면만 보려면 각 README의 데모(목 데이터) 모드를 씁니다.
- 텔레그램 알림까지 받으려면 봇 토큰을 환경 변수로 넣어야 합니다([backend/README.md](backend/README.md)의 '텔레그램').
- 모델 가중치·영상·AIHub 데이터는 레포에 없습니다. AIHub 데이터와 그로 만든 파일은 이용 승인을 받은 사람만 쓰고 재배포하지 않습니다.
- 학과 AWS 배포 절차는 [docs/deploy.md](docs/deploy.md)에 있습니다.

### 테스트

```bash
cd backend && ./gradlew test                                        # DB 테스트는 Docker 필요
python -m unittest discover -s inference/tests -p "test_*.py" -v    # 워커·경보 규칙 (GPU·모델 불필요)
python -m unittest ai/tools/tests/test_build_com8.py ai/labeling/tests/test_merge_judgments.py -v
```

## 폴더 구조

| 폴더 | 내용 | 담당 |
|---|---|---|
| `ai/baseline/` | 문 앞 침입 데이터 전처리, 행동 분류 학습·평가, 최종 모델까지의 흐름 | 강원모, 유나영 |
| `ai/labeling/` | 영상 구간 라벨링 도구, COM-8 두 명 판정 합치기 | 유나영 |
| `ai/tools/` | 포즈 추출, COM-8 학습 데이터 만들기, 오경보·경보 규칙·주의 단계 평가 | 강원모, 유나영 |
| `inference/` | 추론 파이프라인(배치)과 AI 워커(실시간·재생), 주의 단계·재채점 | 강원모, 유나영 |
| `backend/` | Spring Boot 백엔드 (인증, 이벤트 수신, 운영자·주민 API, 텔레그램, 클립) | 서호진, 남주연 |
| `frontend/user/` | 주민용 모바일 웹 | 이창현 |
| `frontend/admin/` | 운영자 웹 | 이창현 |
| `infra/` | 배포용 Docker Compose·nginx, 스모크 테스트 | 서호진 |
| `docs/` | 아키텍처, API 명세(OpenAPI), ERD, 연동 계약, 배포 가이드 | 전원 |

## 협업 규칙

- 브랜치: `feat/<작업ID>-<짧은설명>` (예: `feat/AI-3-fine-classes`)
- 커밋 메시지: `[작업ID] 내용` (예: `[BE-3] 로그인 API와 JWT 발급`)
- `main`에는 PR로만 합치고, 리뷰어 1명 승인 후 머지
- 데이터·영상·모델 가중치·`.env`는 절대 커밋하지 않기 (`.gitignore`에 등록됨)
- 작업 내용과 완료 기준은 팀 문서의 '작업 명세' 탭, 파트 간 약속은 '공통 규약' 탭을 따름
