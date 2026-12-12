# 연동 계약: AI 워커 ↔ 백엔드

> 상태: **확정** · COM-3 · 작성 강원모 · 리뷰 서호진, 남주연
> 기준: 결정 문서 v2.6 (D-03 MVP 범위, D-05 이벤트 스키마, D-10 알림 정책, D-16 감시영역 좌표)
> 이 문서가 머지되면 확정입니다. 이후 변경은 결정 문서 변경 이력에 남기고 관련자 전원이 리뷰합니다.

AI 워커는 "무슨 일이 일어났는가"를 이벤트로 보내고, 백엔드는 "누구에게 언제 알릴지"를 정합니다. 이 문서는 그 경계에서 오가는 요청의 형식과 시점을 정합니다. 각 항목의 **[Must]/[Should]** 는 D-03 기준입니다.

| 정할 것 (아키텍처 초안 v0.1, 10장) | 결정 |
|---|---|
| 이벤트 전송 시점 | 조건 충족 즉시 생성(POST), 종료 시 갱신(PATCH). 알림은 생성 시점에 바로 발송 |
| 클립 업로드 경로 | A안 백엔드 경유 업로드. `clip_url`은 백엔드가 채움 |
| AI 워커 인증 | `X-Worker-Key` 헤더 (API 키) |
| 카메라 수신 중단 감지 | 워커가 60초마다 heartbeat 보고 [Should] |
| 영역 지정용 화면 이미지 | 워커가 스냅샷 업로드 [Should] |
| 좌표 표현 | 원본 전체 프레임 기준 0–1 정규화 (D-16) |
| 행동 enum | `INTRUSION_ATTEMPT` 추가. Must 단계는 이 값만 보냄 (4장) |

---

## 1. 공통 규칙

### 1.1 인증 [Must]
- 워커 전용 API는 `X-Worker-Key: <키>` 헤더로 인증합니다. 키는 32자 이상 임의 문자열이며 백엔드와 워커의 `.env`에 `WORKER_API_KEY`로 둡니다. 레포에는 `.env.example`만 올립니다.
- 워커 키로는 주민·운영자 API를 호출할 수 없고, JWT로는 워커 전용 API를 호출할 수 없습니다.
- 키가 없거나 틀리면 `401 UNAUTHORIZED`.
- 개발과 시연은 HTTP로 호출합니다(결정 문서 D-14). HTTP에서는 워커 키가 암호화 없이 전송되므로 시연이 끝나면 `WORKER_API_KEY`를 교체합니다. 학과 AWS에서 443 포트를 열 수 있으면 HTTPS로만 호출하도록 바꿉니다.

### 1.2 시간
- ISO 8601, 한국 시간(`+09:00`). 예: `2026-11-02T22:14:05+09:00`
- 시각은 초 단위까지 보냅니다(소수점 없음). 백엔드도 초 단위로 저장하고 비교합니다.
- 녹화 영상을 재생할 때도 워커가 재생 시작 시각 기준으로 실제 시각을 만들어 보냅니다.

### 1.3 오류 형식
```json
{ "code": "ZONE_CAMERA_MISMATCH", "message": "zone-201-door는 cam-01의 영역이 아닙니다" }
```

| HTTP | code | 상황 |
|---|---|---|
| 400 | `INVALID_REQUEST` | 필수 필드 누락, enum 값 오류, 시간 형식 오류 |
| 400 | `ZONE_CAMERA_MISMATCH` | `zone_id`가 `camera_id`의 영역이 아님 |
| 401 | `UNAUTHORIZED` | 워커 키 없음 또는 불일치 |
| 404 | `NOT_FOUND` | 없는 카메라·영역·이벤트 |
| 409 | `EVENT_ENDED` | 종료된 이벤트의 등급·종료 시각 변경 시도 |
| 413 | `PAYLOAD_TOO_LARGE` | 클립 50MB 초과 |

### 1.4 멱등성과 재시도 [Must]
- `event_id`는 워커가 만드는 UUID v4입니다. 같은 `event_id`로 다시 POST하면 백엔드는 새로 저장하지 않고 `200`과 현재 상태(3.1)를 돌려주며 **알림도 다시 보내지 않습니다**.
- 같은 PATCH가 다시 오면 재시도로 봅니다. 이미 저장된 것과 같은 `ended_at`이면 `ENDED` 상태여도 `409`가 아니라 `200`을 돌려줍니다(3.2).
- 워커는 네트워크 오류나 5xx에서 1초, 5초, 30초 간격으로 3번 재시도합니다. 그래도 실패하면 `inference/outbox/`에 요청을 쌓아 두고 연결이 돌아오면 순서대로 다시 보냅니다. 4xx는 재시도하지 않고 로그만 남깁니다.

---

## 2. 이벤트 생명주기

```mermaid
sequenceDiagram
    participant W as AI 워커 (로컬 GPU)
    participant B as 백엔드
    participant T as 텔레그램
    participant U as 주민
    W->>B: GET /api/cameras/{camera_id}/config (시작 시, 5분마다)
    Note over W: 침입 시도 확률 0.7 이상이 5구간 연속
    W->>B: POST /api/events (level=SUSPECT)
    B->>B: 영역 유형·영역–세대 매핑으로 대상 결정, 5분 재발송 제한 확인
    B->>T: sendMessage(요약 + U04 링크)
    T-->>U: 알림
    Note over W: 마지막 감지 후 30초간 재감지 없음
    W->>B: PATCH /api/events/{event_id} (ended_at)
    W->>B: POST /api/events/{event_id}/clip (MP4)
    U->>B: GET /api/events/{event_id} (U04, 만료되는 재생 URL)
```

| 단계 | 규칙 |
|---|---|
| 생성 | 이벤트 조건을 처음 충족한 순간 POST. Must 조건은 AI-5 경보 규칙의 침입 의심(SUSPECT) 하나. 주의(CAUTION) 이벤트는 Should |
| 병합 | 같은 추적 대상이 같은 영역에서 다시 감지되면 새 이벤트를 만들지 않음. 감지가 끊긴 뒤 30초(초깃값) 안의 재감지도 같은 이벤트 (D-05) |
| 등급 상향 [Should] | 진행 중인 CAUTION 이벤트가 SUSPECT 조건을 충족하면 PATCH로 `level`과 `action`을 함께 올림. `action`은 기본 등급이 SUSPECT인 행동(4장)만. 내리지는 않음 (3.2) |
| 종료 | 마지막 감지 후 30초 동안 재감지가 없으면 PATCH로 `ended_at`을 보냄. `ended_at`은 30초가 지난 시각이 아니라 **마지막 감지 시각** |
| 최대 길이 | 이벤트가 180초(초깃값)를 넘으면 그 시점에 종료하고, 계속 감지되면 새 이벤트를 만듦. 클립 크기를 제한하기 위한 규칙이며, 새 이벤트의 알림은 백엔드의 5분 재발송 제한에 걸림 |
| 클립 | `started_at` − 5초부터 `ended_at`(마지막 감지) + 5초까지. 종료 확정 시점에는 이미 녹화된 구간이라 바로 잘라서 업로드. 알림은 클립을 기다리지 않음 |
| 알림 (백엔드) | POST로 SUSPECT 이벤트가 들어오면 바로 발송. 클립이 아직 없으면 U04에 "클립 준비 중"을 표시. PATCH로 SUSPECT로 상향된 경우도 발송 [Should]. 상향 알림은 CAUTION 알림을 받은 주민에게도 다시 보내고, 5분 재발송 제한은 POST와 같이 적용 (5장) |

---

## 3. API

### 3.1 `POST /api/events` 이벤트 생성 [Must] · 담당 서호진 (BE-4)

```json
{
  "event_id": "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10",
  "camera_id": "cam-01",
  "zone_id": "zone-201-door",
  "level": "SUSPECT",
  "action": "INTRUSION_ATTEMPT",
  "started_at": "2026-11-02T22:14:05+09:00",
  "confidence": 0.91,
  "model_version": "door-gru-0.1",
  "debug": { "track_id": 3, "fine_code": null }
}
```

| 필드 | 필수 | 설명 |
|---|---|---|
| `event_id` | O | 워커가 만든 UUID v4. 소문자 (예: Python `str(uuid.uuid4())`) |
| `camera_id`, `zone_id` | O | 카메라 설정(3.4)의 값. 영역은 해당 카메라에 속해야 함 |
| `level` | O | `CAUTION` \| `SUSPECT`. Must 단계는 `SUSPECT`만 |
| `action` | O | 4장 enum |
| `started_at` | O | 조건을 충족한 연속 구간의 첫 구간 시작 시각 |
| `confidence` | O | 0–1. 지금까지 구간 중 해당 클래스 확률의 최댓값. 운영자 화면에만 표시 (D-05) |
| `model_version` | O | 예: `door-gru-0.1`, `door-stgcn-0.2` |
| `debug` | X | 디버깅용. 백엔드는 검증하지 않고 저장하거나 무시함. 화면에 표시하지 않음 |

- `ended_at`, `clip_url`은 보내지 않습니다.
- 응답: 새로 만들면 `201`, 같은 `event_id`면 `200`. 본문은 둘 다 `{"event_id": "...", "status": "..."}`이며 `status`는 현재 상태(`OPEN` 또는 `ENDED`)입니다.

### 3.2 `PATCH /api/events/{event_id}` 종료·등급 상향 · 담당 서호진 (BE-4)

```json
{ "ended_at": "2026-11-02T22:14:48+09:00", "confidence": 0.95 }
```

| 필드 | 설명 |
|---|---|
| `ended_at` | [Must] 마지막 감지 시각. 한 번만 설정. 설정되면 이벤트 상태는 `ENDED`. `started_at`보다 앞서면 `400 INVALID_REQUEST` (같은 시각은 허용) |
| `confidence` | [Must] 최댓값이 바뀌었을 때만. 백엔드는 저장된 값보다 클 때만 갱신하고, 같거나 작으면 `200`을 돌려주고 값은 그대로 둠 (outbox 재전송으로 순서가 바뀌어 작은 값이 나중에 올 수 있음) |
| `level`, `action` | [Should] CAUTION → SUSPECT 상향 때만. `action`은 상향과 함께만 바꿀 수 있음 (예: `LOITERING` → `INTRUSION_ATTEMPT`). 진행 중인 CAUTION을 올릴 때는 `level: SUSPECT`와 `action`을 함께 보내고, `action`은 기본 등급이 SUSPECT인 행동(4장: `INTRUSION_ATTEMPT`·`DOOR_TAMPERING`·`REPEATED_KNOCKING`·`WALL_CLIMBING`)만 받음. `action`이 없거나 다른 값이면 `400 INVALID_REQUEST`(`errors`에 `action`). 내리는 요청(`level: CAUTION`)은 `400 INVALID_REQUEST`(`errors`에 `level`). `action`만 보내면 `400 INVALID_REQUEST`(`errors`에 `action`). 이미 `SUSPECT`인 이벤트에 다른 `action`이 오면 `400 INVALID_REQUEST`. 같은 상향 재시도(`level: SUSPECT`와 저장된 것과 같은 `action`, 또는 `action` 없이 `level`만)는 `200` (1.4) |

- 응답 `200` 과 갱신된 이벤트. `ENDED` 상태에서 `level`을 바꾸거나 `ended_at`을 다른 값으로 바꾸면 `409 EVENT_ENDED`. `confidence`는 `ENDED`에서도 위 최댓값 규칙대로 갱신합니다. 이미 저장된 것과 같은 `ended_at`이 다시 오면 재시도로 보고 `200`을 돌려줍니다(1.4).
- 진행 중인 CAUTION 이벤트에 상향과 `ended_at`(·`confidence`)이 함께 오면 모두 반영하고 상향 알림도 만듭니다. 규칙은 요청을 받은 때의 상태(`OPEN`)로 판단합니다.
- 종료된 CAUTION 이벤트에 `level`이 오면 `action`이 없거나 잘못돼도 `409 EVENT_ENDED`입니다(`400`보다 먼저).
- 위 규칙을 하나라도 어기면 요청의 어떤 필드도 반영하지 않습니다. 일부만 저장하지 않습니다.

### 3.3 `POST /api/events/{event_id}/clip` 클립 업로드 [Must] · 담당 남주연 (BE-9)

`multipart/form-data`

| 파트 | 설명 |
|---|---|
| `file` | MP4. H.264(yuv420p), 긴 변 1280px 이하, 15fps, `-movflags +faststart`(브라우저에서 바로 재생되게). 50MB 이하 |
| `clip_started_at` | `started_at` − 5초 |
| `clip_ended_at` | `ended_at` + 5초 |

- 백엔드가 파일을 저장하고(개발 중 로컬 폴더, 배포 후 객체 스토리지) `clip_url`을 채웁니다. 워커는 `clip_url`을 만들지 않습니다.
- 같은 이벤트에 다시 올리면 덮어씁니다(재시도 안전). 응답 `201` `{"event_id": "...", "clip_ready": true}`.
- 이벤트 상태(`OPEN`·`ENDED`)와 관계없이 클립 업로드를 받습니다. 워커 outbox에서 PATCH가 4xx로 빠져도 클립은 올라가게 하기 위해서입니다.
- 주민·운영자에게는 `GET /api/events/{event_id}` 응답에 **만료되는 재생 URL**로 내려줍니다. 저장 경로를 그대로 노출하지 않습니다.
- 배포 플랫폼이 S3 계열로 정해지면 B안(백엔드가 발급한 업로드 URL로 워커가 직접 업로드)으로 바꿀 수 있습니다. 그때는 이 절만 고치고 나머지 계약은 그대로 둡니다.

### 3.4 `GET /api/cameras/{camera_id}/config` 카메라 설정 [Must] · 담당 남주연 (BE-8)

```json
{
  "camera_id": "cam-01",
  "width": 1920,
  "height": 1080,
  "zones": [
    {
      "zone_id": "zone-201-door",
      "type": "PRIVATE",
      "rect": { "x": 0.42, "y": 0.18, "width": 0.20, "height": 0.55 },
      "door_lock_point": { "x": 0.55, "y": 0.47 }
    },
    {
      "zone_id": "zone-common-entrance",
      "type": "COMMON",
      "rect": { "x": 0.05, "y": 0.10, "width": 0.30, "height": 0.80 },
      "door_lock_point": { "x": 0.21, "y": 0.52 }
    }
  ],
  "updated_at": "2026-11-01T10:00:00+09:00"
}
```

- 좌표는 원본 전체 프레임 기준 0–1, 좌상단 원점 (D-16). 워커가 `width`, `height`를 곱해 픽셀로 바꿉니다.
- `type`: `PRIVATE`(세대 전용) \| `COMMON`(공용). 세대 매핑은 응답에 넣지 않습니다. 알림 대상은 백엔드만 압니다 (D-05).
- `door_lock_point`: 세대 전용은 필수, 공용은 선택이며 없으면 `null` (D-16). 모델 입력의 16번째 점이 됩니다. `null`이면 결측으로 처리합니다.
- Must 단계는 시드 데이터로 응답합니다. 백엔드가 준비되기 전에는 워커가 같은 형식의 로컬 파일 `inference/config/<camera_id>.json`을 읽습니다.
- 워커는 시작할 때와 5분마다 다시 읽고, `updated_at`이 바뀌면 영역을 교체합니다.
- 사람이 어느 영역에 있는지는 사람 박스의 아래쪽 중앙(발 위치)이 `rect` 안에 있는지로 판단합니다. 여러 영역에 걸치면 면적이 작은 영역을 고릅니다(AI 워커 규칙).

### 3.5 `POST /api/cameras/{camera_id}/heartbeat` 수신 상태 보고 [Should] · 담당 서호진 (BE-9)

```json
{ "last_frame_at": "2026-11-02T22:15:00+09:00", "fps": 14.8, "worker_version": "0.1.0" }
```

- 워커가 60초마다 보냅니다. 응답 `204`.
- 워커가 아직 첫 프레임을 받지 못했으면 `last_frame_at`과 `fps`는 `null`로 보냅니다. 백엔드는 `null`인 heartbeat를 처음 받은 시각부터 5분 넘게 `null`이 이어지면 영상 수신 중단으로 봅니다. 프레임을 받다가 끊긴 경우에는 `null`로 되돌리지 않고 마지막 프레임 시각을 그대로 보내며 `fps`는 `0`으로 보냅니다. 워커가 재시작해서 `null`이 다시 오더라도, 이전에 프레임을 받은 적이 있으면 백엔드는 마지막으로 받은 프레임 시각을 유지해서 판단합니다.
- 백엔드는 두 경우를 구분합니다 (D-10, 아키텍처 초안 흐름 D).
  - **영상 수신 중단:** heartbeat는 오는데 `last_frame_at`이 5분 넘게 멈춤
  - **워커 통신 중단:** heartbeat 자체가 5분 넘게 안 옴

### 3.6 `PUT /api/cameras/{camera_id}/snapshot` 영역 지정용 이미지 [Should] · 담당 남주연 (BE-8)

- `multipart/form-data`, `file`은 JPEG(원본 비율, 긴 변 1920px 이하), `captured_at`은 촬영 시각.
- 워커가 시작할 때와 10분마다 올립니다. 백엔드는 마지막 한 장만 보관하고 A06에 `captured_at`과 함께 제공합니다. 응답 `204`.

---

## 4. 행동 enum과 AI 데이터 코드 매핑

| `action` | 표시명 | 기본 등급 | 단계 | AI 데이터 코드 |
|---|---|---|---|---|
| `INTRUSION_ATTEMPT` | 침입 시도 | SUSPECT | Must | 3클래스 모델의 `intrusion_attempt` 전체. 세부 분류를 쓰지 않거나 신뢰도가 낮을 때. A17 초인종 계속 누름, A20 문 안쪽 보기 계속 시도는 항상 이 값 |
| `DOOR_TAMPERING` | 문 열기 반복 시도 | SUSPECT | Should | A18 문 오픈 계속 시도, A19 문을 발로 계속 참 |
| `REPEATED_KNOCKING` | 반복 두드림 | SUSPECT | Should | A21 문을 오래 두드림 |
| `LOITERING` | 문 앞 서성거림 | CAUTION | Should | 전조 SY15·SY16·SY17·SY32 또는 영역 체류 시간 규칙 |
| `WALL_CLIMBING` | 월담 | SUSPECT | 조건부 Should | climb_wall, step_over (11/2 AI-14 결과로 포함 여부 결정) |

- **Must 단계 워커는 `INTRUSION_ATTEMPT`만 보냅니다.** 학습 모델이 3클래스(정상·전조·침입 시도)라 세부 행동을 나누지 않기 때문입니다.
- AI-3 결과 세부 클래스의 test F1이 0.8 이상인 것만 `DOOR_TAMPERING`, `REPEATED_KNOCKING`으로 나눠 보내고, 나머지는 `INTRUSION_ATTEMPT`로 보냅니다.
- 백엔드와 프론트는 처음부터 다섯 값을 모두 받을 수 있게 만듭니다. 그래야 Should 단계에서 워커만 바꾸면 됩니다.
- `pulling`(대문 한 번 당기기)은 정상 귀가와 구분이 안 돼 이벤트로 만들지 않습니다.

---

## 5. 백엔드 쪽 약속 (워커가 기대하는 동작)

- 알림 링크는 `{FRONT_URL}/events/{event_id}` 입니다. 미로그인이면 로그인 후 이 주소로 돌아옵니다 (D-09). 프론트 라우트는 이창현이 확인했습니다.
- 공용 영역(`COMMON`) 이벤트는 저장하고 운영자 화면에만 보이며, 주민에게 알리지 않습니다 (D-04).
- 같은 영역·같은 등급 알림은 5분 안에 다시 보내지 않고 이벤트 기록만 남깁니다. 등급 상향(PATCH) 알림도 같습니다 (D-10).
- 백엔드는 AI가 정한 `level`·`action`을 바꾸지 않습니다. 반복 분석 결과(D-15, Should)는 별도 필드로 붙입니다.
- 백엔드는 이벤트 저장과 함께 알림 대상과 정책을 판단하고 알림 작업을 기록한 뒤 응답합니다. 실제 텔레그램 전송은 응답과 분리해서 처리하며 전송이 느리거나 실패해도 `POST`·`PATCH` 응답에는 영향을 주지 않습니다. 전송 실패는 백엔드가 재시도합니다(같은 `event_id` 재전송으로는 알림이 다시 나가지 않으므로).
- 지연 도착 이벤트도 알림을 보냅니다. 알림에는 감지 시각을 쓰고("23시 41분 감지"), 발송 직전 시각과 감지 시각(`started_at`)의 차이가 1분 이상이면 경과를 붙입니다("(3분 전)", 60분 이상은 "(1시간 20분 전)"). 감지 날짜가 발송 날짜와 다르면 날짜도 씁니다. 감지 시각이 발송 시각보다 미래면(워커 PC와 서버 시계 어긋남) 경과는 뺍니다. 재시도해서 늦게 보내도 보내는 시각으로 다시 계산합니다 (D-10 v2.13).
- 텔레그램이나 서버 네트워크 장애로 바로 보내지 못한 알림은 복구된 뒤 늦게라도 보냅니다. 다만 감지 시각부터 24시간이 지나도록 보내지 못한 주민 알림은 보내지 않습니다. 주민의 '실제 의심' 응답으로 보내는 운영자 알림만 응답(알림 생성) 시각부터 24시간을 셉니다 (D-10).
- 5분 재발송 제한은 백엔드 수신 시각이 아니라 감지 시각(`started_at`) 기준으로 판단합니다 (D-10).
- 비교 대상은 같은 영역에서 같은 등급의 알림 작업이 만들어진 이벤트입니다. 등급은 이벤트의 지금 등급이 아니라 알림 작업을 만든 때의 등급입니다(CAUTION 알림 뒤 상향된 이벤트도 CAUTION 비교 대상에 남음). 알림 상태(발송 대기·성공·실패)와 관계없이 비교합니다. 감지 시각 앞뒤 5분 안에 그런 이벤트가 있으면 이번 이벤트는 기록만 합니다. 경계는 제외하므로 정확히 5분 차이면 발송합니다 (D-10).
- 등급 상향 알림의 5분 제한도 상향한 시각이 아니라 그 이벤트의 감지 시각(`started_at`) 기준입니다. 한계: 실제 상향 시점과 `started_at`의 차이는 대부분 15초 안쪽(D-17)이지만 최대 이벤트 길이(180초, 2장)까지 벌어질 수 있어, 그만큼 상향 시각으로 비교했을 때와 결과가 다를 수 있습니다 (D-10).

## 6. 남은 것

- [x] 리뷰: 서호진(3.1, 3.2, 3.5, 5장), 남주연(3.3, 3.4, 3.6)
- [x] 머지 후 공통 규약 '이벤트 JSON'·'API 목록'·'데이터 모델'과 결정 문서 D-05를 이 문서 기준으로 갱신 (강원모, 10/17: 결정 문서 v2.6에서 D-05 확정)
- [x] 프론트 이벤트 상세 라우트 `/events/{event_id}` 확인 (이창현)
