# inference — 실시간 추론 파이프라인(AI-6)과 AI 워커(AI-7)

카메라 영상에서 사람 관절을 뽑아 3.2초 구간마다 행동을 분류하고, 경보 규칙을 채우면 이벤트를 백엔드로 보냅니다.

```
영상(15fps) → 사람 검출·추적(YOLO11m) → 관절 15개(YOLO11m-pose) + 도어락 위치(카메라 설정) → 48프레임 구간
  → 2층 양방향 GRU(정상·전조·침입 시도·월담) → 경보 규칙(체류·주의) → 백엔드 POST/PATCH·클립
```

## 최종 설정 (`settings.yaml`, 12/20 기준)

| 항목 | 값 | 근거 |
|---|---|---|
| 모델 | `unified-gru-com8-1201` (`models/unified_com8_1201.pt`) | AI-14 통합 모델을 COM-8로 재학습 (AI-17, [ai/baseline](../ai/baseline/README.md#최종-모델까지)) |
| 감지 | 구간의 침입 시도 확률 0.5 이상 | D-17, AI-17 |
| SUSPECT | 최근 14초 구간 중 40% 이상이 감지 (체류 규칙) | COM-5 P1·P3에서 고르고 P2·P4·P5에서 평가 |
| CAUTION | 문 앞 체류 10초 → 주의, 이어서 SUSPECT 조건을 채우면 같은 이벤트를 상향 | AI-16, #103 |
| 재발송 제한 | 같은 영역·등급 5분 (백엔드에서 처리) | D-10 |

COM-5 P2·P4·P5에서 기존 규칙(확률 0.7 이상 5구간 연속)과 비교하면 오경보는 정상 영상 시간당 38.8건에서 23.5건, 정상 귀가 중 경보는 18/24에서 9/24로 줄었고, 침입 탐지는 22/30에서 24/30이 되었습니다. 알림 지연 중앙값은 4.6초에서 11.6초로 늘었습니다. 최종 규칙의 수치는 `pipeline.py`로 만든 `events.csv`·`windows.csv`를 `ai/tools/eval_ai8.py`(오경보·탐지·지연·구간 AUC)로 계산합니다. `ai/tools/sim_alarm.py`는 기존 k구간 연속 규칙(th·k)을 비교할 때만 씁니다(체류 규칙 값은 넣지 않음). 주의 단계는 `ai/tools/eval_caution.py`로 계산하며, `rescore_poses.py`의 `features_frames.csv`(문 앞 여부)와 `windows.csv`가 입력입니다.

모델 파일(`models/*.pt`)과 영상은 레포에 없습니다(`.gitignore`). AIHub 데이터와 그로 만든 파일은 이용 승인을 받은 사람만 쓰고 재배포하지 않습니다.

## 설치

실시간 모드는 NVIDIA GPU를 권장합니다. 재생 모드와 테스트는 GPU·모델 없이 됩니다.

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install numpy pyyaml requests opencv-python
pip install torch --index-url https://download.pytorch.org/whl/cu126   # GPU가 없으면 pip install torch
pip install ultralytics                                               # 실시간 모드(검출·포즈)에만 필요
# 클립을 자르려면 ffmpeg가 PATH에 있어야 함
```

## 파일

| 파일 | 하는 일 |
|---|---|
| `pipeline.py` | AI-6 배치: 영상 폴더 → `events.csv`·`windows.csv`·`light.csv`·`poses/` (COM-5 평가 입력) |
| `worker.py` | AI-7 워커: 영상을 CCTV처럼 재생하며 이벤트를 백엔드로 보냄. `windows.csv` 재생 모드도 있음 |
| `video_io.py` · `perception.py` · `classifier.py` · `alarm.py` | 15fps 읽기 · 검출·추적·포즈 · 3.2초 구간 분류 · 경보 규칙과 병합 |
| `backend_client.py` · `clip.py` | 백엔드 전송(재시도·outbox) · 클립 자르기(ffmpeg) |
| `settings.yaml` · `config/` | 검출·구간·모델·경보 설정 · 카메라 설정(contracts 3.4 형식, 백엔드를 못 읽을 때) |
| `tools/mock_backend.py` · `tests/test_worker.py` | 계약 검사용 목업 백엔드 · 워커 테스트 |

## AI 워커 (AI-7)

워커는 [contracts](../docs/contracts.md) 2·3장대로 보냅니다.

| 시점 | 요청 |
|---|---|
| 시작할 때, 5분마다 | `GET /api/cameras/{camera_id}/config` (실패하면 `--camera-config` 파일) |
| 침입 시도 확률 0.5 이상인 구간이 최근 14초 중 40% 이상 (`dwell_sec`·`dwell_frac`) | `POST /api/events` (SUSPECT, `started_at` = 그 14초 안 첫 감지 구간의 시작) |
| 마지막 감지 후 30초 동안 재감지 없음 | `PATCH /api/events/{event_id}` 한 번 (`ended_at` = 마지막 감지, 최종 `confidence`) |
| 그다음 | `POST /api/events/{event_id}/clip` (시작 5초 전 ~ 끝 5초 후, H.264 1280px 15fps) |
| 60초마다 | `POST /api/cameras/{camera_id}/heartbeat` (Should, 없으면 첫 실패만 로그) |
| [Should] 문 앞 체류가 `alarm.caution_sec`(10초, 0이면 끔)를 넘음 | `POST /api/events` (CAUTION, LOITERING, `started_at` = 체류 시작) |
| [Should] 그 CAUTION 이벤트가 위 SUSPECT 조건을 채움 | `PATCH /api/events/{event_id}` `{level: SUSPECT, action: INTRUSION_ATTEMPT}` (같은 event_id, contracts 3.2) |

- 시각은 "재생 시작 시각 + 영상 안 초"를 한국 시간 초 단위로 보냅니다 (`2026-11-07T10:00:10+09:00`).
- 요청은 한 줄로 순서대로 보내서 같은 이벤트의 POST → PATCH → 클립이 뒤바뀌지 않습니다.
- 시작할 때 카메라 설정 GET이 401·403이면 "WORKER_API_KEY 확인"을 띄우고 멈춥니다(로컬 설정으로 넘어가면 이벤트가 전부 401로 빠지므로). 404·네트워크 오류일 때만 `--camera-config`로 넘어갑니다.
- 클립 파일이 없는 등 보낼 파일을 못 열면 그 요청만 버리고 로그를 남깁니다. 뒤 요청은 계속 나갑니다.
- 종료 PATCH의 `confidence`는 POST 때와 달라졌을 때만 넣습니다(contracts 3.2).
- 네트워크 오류·5xx는 1·5·30초 뒤 다시 보내고, 그래도 안 되면 `inference/outbox/outbox.jsonl`에 쌓았다가 30초마다 앞에서부터 다시 보냅니다. 워커를 다시 켜도 남은 것부터 보냅니다. 4xx는 다시 보내지 않고 로그만 남깁니다.
- 경보 규칙은 `alarm.AlarmTracker` 하나를 배치(AI-6)와 워커가 같이 씁니다. 워커는 사람이 사라져 구간이 안 들어와도 30초가 지나면 이벤트를 닫습니다(닫는 시점만 다르고 결과는 배치와 같음).

### 실행 (PowerShell, 레포 루트)

```powershell
$env:WORKER_API_KEY = "<백엔드 .env의 WORKER_API_KEY와 같은 값>"   # 레포·채팅에 넣지 않기

# 실시간: GPU로 영상을 실제 속도로 재생하며 추론
python inference/worker.py --backend http://localhost:8080 --camera-id cam-01 `
  --camera-config inference/config/com5-P1.json --video C:\p_project\COM_5\P1\COM5_P1_I1-A18_lit_01.mp4

# 재생: AI-6 windows.csv로 같은 이벤트를 원래 간격대로 (GPU 없이 시연 가능, --video는 클립용)
python inference/worker.py --backend http://localhost:8080 --camera-id cam-01 `
  --replay-windows C:\p_project\ai6_com5\windows.csv --video C:\p_project\COM_5\P1\COM5_P1_I1-A18_lit_01.mp4

# 백엔드 없이 보낼 요청만 확인
python inference/worker.py --dry-run --camera-id cam-01 --camera-config inference/config/com5-P1.json `
  --replay-windows C:\p_project\ai6_com5\windows.csv --replay-video COM5_P1_I1-A18_lit_01.mp4 --fast
```

| 옵션 | 뜻 |
|---|---|
| `--speed 4` | 4배 빨리 재생(보내는 시각은 영상 시간 기준) |
| `--fast` | 기다리지 않고 최대한 빨리(테스트용) |
| `--start-at 2026-11-16T20:00:00+09:00` | 영상 0초의 실제 시각 (기본 지금) |
| `--no-clip` · `--no-heartbeat` | 클립·heartbeat 끄기 |
| `--out` | 클립·`worker.log`·`sent.jsonl`(보낸 이벤트 기록) 폴더, 기본 `inference/runs_worker/` |
| `--replay-zone zone-201-door` | 재생할 때 보낼 영역 id. windows.csv의 `zone_id`(만든 실행의 영역, 예: `com5-P1-door`)가 카메라 설정에 없으면 이 값으로 바꿉니다. 없으면 카메라의 세대 전용 영역이 하나일 때 그 영역으로 바꾸고, 로그에 `[재생] 영역 [...] → ...`가 남습니다. 실서버 카메라로 재생할 때 확인하세요 |

`--camera-id`는 백엔드 DB의 카메라 id입니다. 이벤트의 `zone_id`는 카메라 설정의 영역 id라서, 시연 영상의 구도와 맞는 영역·도어락 위치가 백엔드 시드(또는 A06)에 있어야 합니다.

### 테스트

```powershell
python -m unittest inference/tests/test_worker.py -v
```

GPU·모델 없이 목업 백엔드로 확인합니다: 경보 실시간/배치 결과 일치, 같은 POST 두 번이면 알림 한 번, 장애 때 outbox에 쌓였다가 순서대로 보냄, 재시작 후 outbox, 4xx는 재시도 안 함, 클립 파일이 없어도 전송이 멈추지 않음, 워커 키가 틀리면 시작할 때 멈춤, 재생 모드 전체 흐름(POST·PATCH 한 번·시각 형식), 클립(ffmpeg 있으면 H.264·yuv420p·1280×720·15fps), 카메라 설정 백엔드→로컬 대체.

목업 백엔드를 따로 띄워 워커를 붙여 볼 수도 있습니다.

```powershell
python inference/tools/mock_backend.py --port 8099 --key <키> --config inference/config/com5-P1.json --camera-id cam-01
```

### 한계 (Must)

- 카메라 하나에 한 명만 추적합니다(AI-6과 같음). 여러 명이 동시에 있으면 한 명만 판단합니다.
- 클립은 녹화 파일에서 자릅니다. 실제 카메라 스트림이면 녹화 버퍼가 필요합니다.
- CAUTION(AI-16)은 `alarm.caution_sec: 10`으로 켜져 있습니다. 실시간 모드는 프레임마다 문 앞 여부를 계산하고(발 위치가 도어락에서 몸통 × `door_k` 안, #89와 같은 계산), 재생 모드는 `--replay-frames`(rescore_poses.py의 features_frames.csv)가 있어야 판단합니다.
  - 프레임 파일 만들기 (저장된 poses와 클립별 도어락 좌표, 모델 없이):
    ```bash
    python inference/rescore_poses.py --poses <poses 폴더> --run-json <run.json> --door-points <door_points.csv> --no-model --out runs/feat
    # → runs/feat/features_frames.csv (video, t, present, in_zone, door_zone …)
    python inference/worker.py --settings <caution_sec를 켠 settings> --replay-windows windows.csv \
        --replay-video <영상>.mp4 --replay-frames runs/feat/features_frames.csv ...
    ```
- 상향 PATCH에는 `action`을 꼭 같이 보냅니다(없거나 LOITERING이면 백엔드가 400). SUSPECT가 먼저 열려 있으면 CAUTION은 따로 열지 않습니다.
