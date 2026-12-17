# API 공통 규약 (BE-2)

> 상태: **초안** · BE-2 · 작성 서호진 · 리뷰 남주연, 이창현, 강원모
> 기준: 결정 문서 v2.11, `docs/contracts.md`(확정), 노션 공통 규약 'API 목록(초안)'·'데이터 모델', `docs/tables.md`(#45), 화면 정의서 10/16(8.2절 화면별 API 요청), 작업 명세 BE 분담(10/13 재분배)
> 주민·운영자 웹 API를 BE 담당 두 명이 나눠 정의해도 모양이 같도록 맞추는 규칙입니다.
> AI 워커 API 6개는 `docs/contracts.md`로 확정된 계약이라 그대로 따릅니다. 주민·운영자 API는 노션 공통 규약 'API 목록(초안)'에서 출발해 BE-2에서 확정하며 바꾼 곳은 8장에 표시합니다.

---

## 1. 기본

- 모든 API는 `/api`로 시작합니다. 상태 확인 `GET /health`만 예외입니다.
- 요청·응답 본문은 기본적으로 JSON(UTF-8)입니다. 파일 업로드는 `multipart/form-data`, 파일 다운로드(예: 내보내기)는 해당 파일 형식의 Content-Type을 씁니다.
- 시연 배포는 HTTP 기준입니다(D-14). 학과 AWS에서 443 포트를 열 수 있으면 HTTPS로 바꿉니다.

## 2. 경로 규칙

| 구분 | 경로 | 인증 | 예 |
|---|---|---|---|
| 인증 | `/api/auth/...` | 없음 | `POST /api/auth/login` |
| 내 정보 | `/api/me` | JWT(RESIDENT·OPERATOR) | `GET /api/me` |
| 주민 전용 | `/api/me/...` 하위 | JWT(RESIDENT) | `GET /api/me/events`, `POST /api/me/telegram` |
| 운영자 전용 | `/api/operator/...` | JWT(OPERATOR) | `GET /api/operator/reports` |
| 주민·운영자 공용 | `/api/events/{event_id}` | JWT(역할별 권한 확인) | `GET /api/events/{event_id}` (contracts 3.3) |
| 이벤트에 대한 주민 행동 | `/api/events/{event_id}/response`, `/report` | JWT(RESIDENT). 운영자가 호출하면 `403 FORBIDDEN` | `POST /api/events/{event_id}/report` |
| 워커 전용 | `contracts.md` 3장 그대로 | `X-Worker-Key` | `POST /api/events` |

- `/api/me`는 로그인한 주민·운영자 모두 씁니다. 그 아래 하위 API(`/api/me/events`, `/api/me/telegram` 등)는 주민 전용이라 RESIDENT만 허용합니다. API마다 허용 역할은 OpenAPI 상세 명세에 적습니다.
- 자원 이름은 복수 명사와 kebab-case를 씁니다. 예: `/api/operator/buildings`
- 조회·생성·수정이 아닌 동작은 하위 경로로 둡니다. 예: `POST /api/operator/events/{event_id}/check`
- 워커 API와 주민·운영자 API는 아래처럼 경로가 겹치는 곳이 있습니다. 그래서 인증 규칙은 경로 단위가 아니라 **메서드+경로 단위**로 겁니다(BE-3). 워커 키로는 주민·운영자 API를, JWT로는 워커 API를 호출할 수 없습니다(contracts 1.1).
    - `POST /api/events`(워커 생성)와 `GET /api/events/{event_id}`(JWT 조회): 경로 앞부분이 같음
    - `PATCH /api/events/{event_id}`(워커 종료·상향)와 `GET /api/events/{event_id}`(JWT 조회): 경로가 같음
    - `POST /api/events/{event_id}/clip`(워커)과 `POST /api/events/{event_id}/response`·`/report`(JWT): 메서드까지 같고 마지막 경로만 다름

## 3. 인증

인증 구현은 BE-3(남주연)입니다. 이 장은 다른 API가 따를 규칙만 정합니다.

### 3.1 로그인
`POST /api/auth/login`

```json
{ "login_id": "resident201", "password": "..." }
```

```json
{
  "access_token": "eyJ...",
  "token_type": "Bearer",
  "expires_in": 604800,
  "user": { "user_id": 3, "role": "RESIDENT", "unit_id": 2 }
}
```

- 주민·운영자가 같은 API를 씁니다. 화면 이동은 `role`로 나눕니다(U01·A01).
- 아이디나 비밀번호가 틀리면 어느 쪽이 틀렸는지 알리지 않고 `401 LOGIN_FAILED`를 돌려줍니다.

### 3.2 토큰 사용
- 요청 헤더에 `Authorization: Bearer <access_token>`을 넣습니다.
- 토큰 유효기간은 7일이고 refresh token은 없습니다(D-09).
- 토큰에는 `user_id`·`role`·`token_version`이 들어갑니다. 서버의 `token_version`과 다르면 만료로 봅니다(D-09 강제 만료).
- 서버 로그아웃 API는 없습니다. FE가 토큰을 지우고 U01로 이동합니다(D-09).
- 토큰이 없거나 만료되면 `401 UNAUTHORIZED`, 역할이나 세대 권한이 없으면 `403 FORBIDDEN`입니다.
- 주민이 다른 세대 이벤트나 공용(`COMMON`) 이벤트를 열면 `403 FORBIDDEN`입니다(D-04). 없는 이벤트는 `404 NOT_FOUND`입니다.

## 4. 요청·응답 형식

- **필드 이름은 snake_case**입니다. contracts의 `event_id`, `started_at`과 맞춥니다.
- **성공 응답은 감싸지 않습니다.** `{"data": ...}` 없이 객체나 목록 응답(5장)을 바로 돌려줍니다. contracts 응답과 같은 방식입니다.
- 상태 코드: 생성 `201`, 조회·변경 `200`, 본문 없는 성공 `204`
- 값이 없는 필드는 빼지 않고 `null`로 보냅니다. FE가 필드가 있는지 따로 확인하지 않아도 됩니다.
- **시각**은 ISO 8601 한국 시간 초 단위입니다(contracts 1.2). 예: `2026-11-02T22:14:05+09:00`
    - 백엔드 구현: 요청·응답 DTO의 시각은 `OffsetDateTime`, 엔티티는 `LocalDateTime`(한국 시간)이며 `KstTime.toApi()`·`fromApi()`로 바꿉니다. `spring.jackson.time-zone`은 설정하지 않습니다(BE-3·BE-7)
- **ID**
    - `event_id`: UUID 문자열(워커가 만듦)
    - `camera_id`, `zone_id`: 문자열(예: `cam-01`, `zone-201-door`)
    - 건물·세대·사용자·신고 등 그 밖의 ID: 숫자
- **enum**은 대문자 문자열로 보냅니다(예: `SUSPECT`, `NORMAL`, `FALSE_POSITIVE`). 한글 표시명은 FE가 바꿉니다(화면 정의서 8.3). FE는 모르는 값이 와도 깨지지 않게 '확인 중'으로 표시합니다.
- 비밀번호 해시(`password_hash`), 클립·스냅샷 저장소 키(`clip_key`, `snapshot_key`), 카메라 RTSP 주소(`stream_url`), 워커 키는 주민·운영자 API 응답에 넣지 않습니다. 클립은 만료되는 재생 URL로만 줍니다(contracts 3.3).
- 필드 이름은 가능한 한 `docs/schema.sql` 컬럼 이름을 그대로 씁니다(예: `training_consent`, `note`, `caution_alert_enabled`). DB와 API 이름이 같으면 FE·BE·내보내기에서 헷갈리지 않습니다.

## 5. 목록과 페이지네이션

요청: `?page=0&size=20`

- `page`는 0부터 시작합니다. `size` 기본값은 20이고 최대 100입니다.
- 필터는 쿼리 파라미터로 받습니다. 기간은 `from`·`to`(ISO 8601), 여러 값은 쉼표로 이어 씁니다.
- ISO 8601 시각을 쿼리 파라미터로 보낼 때는 `+09:00`의 `+`를 `%2B`로 인코딩합니다. 인코딩하지 않으면 `+`가 공백으로 읽힙니다. FE는 `URLSearchParams` 등으로 쿼리 문자열을 만듭니다.

```
GET /api/me/events?level=SUSPECT,CAUTION&from=2026-11-01T00:00:00%2B09:00
```

- 기본 정렬은 API마다 적습니다. 이벤트 목록은 `started_at` 최신순입니다.

응답(`items`에는 API마다 정한 항목 객체가 들어갑니다):

```json
{
  "items": [ { "event_id": "8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10" } ],
  "page": 0,
  "size": 20,
  "total_count": 42
}
```

## 6. 오류

### 6.1 형식
contracts 1.3과 같은 형식을 씁니다.

```json
{ "code": "REPORT_ALREADY_EXISTS", "message": "이미 오탐 신고한 이벤트예요." }
```

- FE는 `code`로 분기하고 `message`는 그대로 보여 주거나 참고만 합니다.
- 입력 검증 오류(`400 INVALID_REQUEST`)에서만 어떤 칸이 틀렸는지 `errors`를 덧붙입니다. 폼 화면(U05 사유, A08 근거)에서 칸 옆에 안내하기 위해서입니다.
- 필드끼리 비교하거나 저장된 값과 비교하는 입력 오류에도 같은 모양(`입력값을 확인해 주세요.` + `errors`)으로 `errors`를 붙입니다. 예: 워커 PATCH에서 `action`만 옴, `ended_at`이 `started_at`보다 앞섬. 서버는 `ApiException.invalid(errors)`로 던지고 `field`는 API 필드 이름(snake_case)입니다. 칸을 특정할 수 없는 오류에는 `errors` 키를 넣지 않습니다.

```json
{
  "code": "INVALID_REQUEST",
  "message": "입력값을 확인해 주세요.",
  "errors": [ { "field": "note", "reason": "판정 근거를 입력해 주세요." } ]
}
```

- `500`에는 서버 내부 내용(예외 이름, 스택)을 넣지 않습니다.

### 6.2 공통 코드

| HTTP | code | 상황 |
|---|---|---|
| 400 | `INVALID_REQUEST` | 필수 값 누락, enum 오류, 형식 오류 |
| 401 | `UNAUTHORIZED` | 토큰·워커 키 없음, 만료, `token_version` 불일치 |
| 401 | `LOGIN_FAILED` | 아이디 또는 비밀번호 불일치 |
| 403 | `FORBIDDEN` | 역할이나 세대 권한 없음, 주민의 공용 이벤트 접근 |
| 404 | `NOT_FOUND` | 없는 자원 |
| 405 | `METHOD_NOT_ALLOWED` | 지원하지 않는 메서드 ("지원하지 않는 요청 방식이에요.") |
| 413 | `PAYLOAD_TOO_LARGE` | 업로드 크기 초과 |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | 지원하지 않는 Content-Type ("지원하지 않는 요청 형식이에요.") |
| 500 | `INTERNAL_ERROR` | 서버 오류 |
| 503 | `SERVICE_UNAVAILABLE` | 서버 설정이 없어 지금 쓸 수 없는 기능. 예: 텔레그램 봇 토큰·이름이 없을 때 U07 연결 시작 (BE-9) |

### 6.3 업무 규칙 코드

결정 문서 규칙을 어긴 요청입니다. 담당자가 API를 정의하면서 이 표에 추가합니다. 이름은 `대상_상황` 대문자 snake_case입니다.

| HTTP | code | 상황 | 근거 |
|---|---|---|---|
| 409 | `REPORT_ALREADY_EXISTS` | 이미 신고한 이벤트에 다시 신고 | D-07 |
| 409 | `RESPONSE_LOCKED` | 신고 후 응답 변경 시도 | D-06 |
| 409 | `VERDICT_ALREADY_EXISTS` | 이미 판정한 이벤트에 다시 판정 | D-06(v2.8) |
| 409 | `ZONE_ALREADY_EXISTS` | (A06) 이미 있는 `zone_id`로 감시영역 생성 | 9장(`zone_id` 운영자 입력) |
| 409 | `TELEGRAM_ALREADY_LINKED` | 이미 텔레그램이 연결된 사용자가 연결 시작 | 아키텍처 흐름 C |
| 400 | `ZONE_CAMERA_MISMATCH` | (워커) 영역이 카메라 소속이 아님 | contracts |
| 409 | `EVENT_ENDED` | (워커) 종료된 이벤트 변경 | contracts |

- 중복 요청(같은 신고를 두 번 보냄)도 `409`로 돌려줍니다. FE는 이미 반영된 것으로 보고 화면을 다시 조회합니다.
- A06 감시영역의 입력 규칙(공용 영역에 세대 지정, 세대 전용 영역의 세대 누락·중복·도어락 누락, 프레임 밖 사각형, 없는 카메라·세대)은 **새 코드를 만들지 않고** `400 INVALID_REQUEST` + `errors`로 돌려줍니다. 입력값 문제라 FE가 `errors[].field`(`unit_ids`, `rect`, `door_lock_point` 등)로 해당 칸을 표시하면 됩니다(BE-8)

## 7. 문서화 (OpenAPI)

### 7.1 작성 순서
- BE-2에서는 `docs/openapi.yaml`을 **먼저 직접 작성**해 API 계약을 정합니다. 백엔드 골격(BE-3)이 나오기 전에도 FE·AI가 이 파일로 목업을 만들 수 있게 하기 위해서입니다.
- 골격이 생기면 springdoc-openapi Swagger UI에서 이 파일을 띄워 봅니다(`springdoc.swagger-ui.url`).
- 구현 후에는 springdoc이 코드에서 만든 명세(`/v3/api-docs.yaml`)와 `docs/openapi.yaml`을 비교해 다른 곳이 있으면 담당자와 협의해 맞춥니다. 계약을 바꿀 때는 FE·AI에 알립니다.
- 각자 맡은 API는 같은 `docs/openapi.yaml`에 작성합니다. 공통 컴포넌트(`ErrorResponse`, 페이지 응답, 보안 스킴)는 서호진이 먼저 넣고 최종 정리도 서호진이 합니다.
- 공통 컴포넌트와 기본 구조를 먼저 main에 머지한 뒤 담당 API는 각자 브랜치에서 작성합니다. 같은 파일을 고치는 PR은 하나씩 순서대로 머지하고 충돌이 나면 최신 main을 받아 해결합니다.

### 7.2 작성 규칙
- 태그는 `인증`, `공용`, `주민`, `운영자`, `워커` 다섯 개로 나눕니다. `공용`은 주민·운영자가 같이 쓰는 API(`GET /api/me`, `GET /api/events/{event_id}`)와 `/health`입니다. 구현할 때 컨트롤러 `@Tag`도 같은 이름을 씁니다.
- `summary` 앞에 화면 ID를 붙입니다. 예: `U04 이벤트 상세`, `A08 판정 저장`
- 보안 스킴은 `bearerAuth`(JWT)와 `workerKey`(`X-Worker-Key`) 두 개를 등록합니다.
    - 로그인과 `/health`는 인증 없이 접근합니다(`security: []`).
    - 주민·운영자 API는 `bearerAuth`, 워커 API는 `workerKey`를 적용합니다.
    - JWT API의 허용 역할(RESIDENT·OPERATOR)과 세대별 접근 제한은 API마다 `description`에 적습니다.
- 오류 응답은 공통 스키마 `ErrorResponse` 하나를 모든 API가 참조합니다. `code`·`message`는 필수이고 `errors`(`field`·`reason` 배열)는 선택입니다. 6.1의 두 예시가 모두 이 스키마로 유효합니다.

```yaml
ErrorResponse:
  type: object
  required: [code, message]
  properties:
    code: { type: string, example: NOT_FOUND }
    message: { type: string }
    errors:
      type: array
      items:
        type: object
        required: [field, reason]
        properties:
          field: { type: string }
          reason: { type: string }
```

## 8. API 목록 초안과 분담

경로는 초안입니다. 담당자가 정의하면서 확정합니다. 노션 공통 규약 'API 목록(초안)'의 경로를 그대로 쓰고 빠진 화면 API만 더했습니다. 공통 규약과 다른 곳은 `(변경)`, 새로 넣은 곳은 `(추가)`로 표시했습니다. 담당은 작업 명세 BE 분담(10/13)을 따르며 각자 구현할 API를 각자 정의합니다.

**우선순위**는 결정 문서 D-03(v2.9) 기준입니다. 워커 API는 contracts에 적힌 [Must]/[Should]를 따릅니다. 시간이 부족하면 **Must부터** 먼저 정의해 FE·AI가 목업에 쓰게 합니다.

**openapi.yaml 작성 순서:** FE 연동(10/27 시작)에 먼저 필요한 순서로 올립니다. AI 쪽은 contracts로 충분합니다.

1. `POST /api/auth/login`
2. `GET /api/me`
3. `GET /api/me/events` (U03)
4. `GET /api/events/{event_id}` (U04)
5. 나머지 Must

- **Must:** U01·U03·U04·U05·U06·U07(텔레그램 연결), A01·A08, 판정 데이터 내보내기
- **Should:** U02 현황, U07 주의 알림 설정, A06 감시영역 지정, A07 이벤트 조회, 카메라 heartbeat 수신(끊김 알림은 구현 안 함)
- **Could:** A02 전체 현황, A03~A05 관리 UI (Must 단계는 시드 데이터로 대체)

### 8.1 서호진

| 우선순위 | 화면 | 메서드·경로 | 내용 | 작업 |
|---|---|---|---|---|
| Must | 워커 | `POST /api/events`, `PATCH /api/events/{event_id}` | contracts 3.1·3.2 그대로 | BE-4 |
| Must | U07 | `POST /api/me/telegram` | 연결 코드·딥링크 발급 | BE-9 |
| Must | U07 | `GET /api/me/telegram` | 연결 상태(미연결·대기·만료·연결됨) (추가) | BE-9 |
| Must | U07 | `DELETE /api/me/telegram` | 연결 해제 (추가) | BE-9 |
| Must | U03 | `GET /api/me/events` | 내 세대 이벤트 목록·필터. 열람·응답·신고·검토 상태 포함. `unanswered=true`로 응답이 필요한 이벤트만 | BE-12 (#78) · 서호진 |
| Should | 워커 | `POST /api/cameras/{camera_id}/heartbeat` | contracts 3.5 그대로. 받아서 저장만(끊김 알림은 구현 안 함) | BE-18 (#107) |
| Should | U07 | `GET /api/me/settings`, `PATCH /api/me/settings` | 주의 알림 설정 (추가) | BE-14 (#90) |
| Should | U02 | `GET /api/me/home` | 내 세대 현황(건물·세대, 미확인 수, 최근 이벤트 2개, 최근 검토 결과, 텔레그램 연결 상태, 응답이 필요한 이벤트 최대 3개) (추가) | BE-14 (#90) |
| 제외 | U04·A07 | 필드 `repeat_analysis` | 반복 이벤트 분석 결과 (아래 참고). 이번 범위 제외(D-15) | BE-11 |
| Could | A02 | `GET /api/operator/dashboard` | 전체 현황(카메라 수신 상태, 미열람·검토 대기·미매핑 수) (추가) | 작업 명세 미배정 · 서호진 |
| 선택 | 텔레그램 | `POST /api/telegram/webhook` | 텔레그램 서버가 호출. 쓰지 않음(webhook으로 바꿀 때만, 아래 참고) (추가) | BE-9 |

- **`repeat_analysis`:** 새 경로가 아니라 `GET /api/events/{event_id}`와 A07 목록 응답에 붙는 필드입니다. 판단 근거(집계 기간, 영역, 이벤트 수·목록)를 담습니다(D-15, contracts 5장). 이번 범위에서 제외해 이 필드는 만들지 않았습니다(D-15).
- **텔레그램 webhook:** 텔레그램 메시지는 long polling으로 받고 webhook은 쓰지 않습니다(D-03, D-14). webhook으로 바꾼다면 텔레그램 서버가 이 경로로 Start 메시지를 보내고, FE는 호출하지 않으며 JWT 대신 텔레그램 `X-Telegram-Bot-Api-Secret-Token` 헤더로 확인합니다.
- **API가 아닌 서버 내부 작업(서호진):** 아래는 서버 안에서 처리되어 API 명세에는 넣지 않습니다.
    - 알림 발송 작업자와 재시도(notification outbox)
    - 카메라 끊김 감지와 장애·복구 알림은 구현하지 않음(heartbeat는 저장만)
    - 주민 '실제 의심' 응답 시 운영자 알림(D-10 Should): 남주연의 응답 API가 SUSPICIOUS로 저장할 때 서호진의 알림 모듈을 호출합니다. 호출 방법(메서드 이름·인자)은 담당자 간 코드에서 맞춥니다
    - 운영자 텔레그램 수신처: 화면 없이 설정값(D-10)

### 8.2 남주연

| 우선순위 | 화면 | 메서드·경로 | 내용 | 작업 |
|---|---|---|---|---|
| Must | 모두 | `GET /health` | 상태 확인. 선배포(BE-5)에도 사용 | BE-3 |
| Must | U01·A01 | `POST /api/auth/login` | 로그인 | BE-3 |
| Must | U01·A01·U07 | `GET /api/me` | 내 계정·역할·세대. 주민·운영자 공용 (추가) | BE-3 |
| Must | 워커 | `POST /api/events/{event_id}/clip` | contracts 3.3 그대로 | BE-9 |
| Must | 워커 | `GET /api/cameras/{camera_id}/config` | contracts 3.4 그대로. Must 단계는 시드로 응답 | BE-8 |
| Must | U04·A07·A08 | `GET /api/events/{event_id}` | 이벤트 상세·만료되는 재생 URL, 열람 시각 기록. A08 신고 대상 클립 확인에도 씀 | BE-10 |
| Must | U04 | `POST /api/events/{event_id}/response` | 의심·잘 모르겠어요 응답. 신고 전까지 변경 가능. `NORMAL`은 받지 않음. RESIDENT 전용, 운영자는 `403` (변경) | BE-10 |
| Must | U05 | `POST /api/events/{event_id}/report` | 오탐 신고. `fp_report`와 `NORMAL` 응답을 한 트랜잭션으로 저장. 본문 `reason`·`detail`·`training_consent`. RESIDENT 전용, 운영자는 `403` (변경) | BE-10 |
| Must | A08 | `GET /api/operator/reports` | 신고 목록 | BE-8 |
| Must | A08 | `POST /api/operator/events/{event_id}/verdict` | 판정·근거 저장(이벤트당 1회, 저장 후 잠금). A08 신고 건은 필수, A07 일반 이벤트는 선택이며 같은 API를 씀(D-06) | BE-8 |
| Must | (화면 없음) | `GET /api/operator/export` | 판정 완료 데이터 내보내기(D-12). 응답 형식은 9장 | BE-10 (#82) · 강원모 |
| Should | 워커 | `PUT /api/cameras/{camera_id}/snapshot` | contracts 3.6 그대로. 저장소·`<img>`용 서명 URL을 클립과 같이 쓰려고 BE-8에서 옮김. 구현하지 않음 | BE-9 (남주연, 클립 저장소) |
| Should | A06 | `GET /api/operator/cameras/{camera_id}/snapshot` | 스냅샷 조회. 위와 같은 이유로 BE-8에서 옮김. 구현하지 않음 | BE-9 (남주연, 클립 저장소) |
| Should | A06 | `GET·POST /api/operator/zones`, `GET·PUT /api/operator/zones/{zone_id}` | 감시영역 조회·생성·수정. **삭제 없음**(9장) | BE-8 |
| Should | A06 | `GET /api/operator/cameras`, `GET /api/operator/units` | A06에서 카메라·대상 세대를 고르는 **조회만** (추가). 등록·수정은 아래 Could | BE-8 |
| Should | A07 | `GET /api/operator/events` | 운영자 이벤트 목록·필터(기간·영역 유형·세대·등급·행동·본인 열람) | BE-8 |
| Should | A07 | `POST /api/operator/events/{event_id}/check` | 운영자 확인 처리 (추가) | BE-8 |
| Could | A05 | `/api/operator/cameras` | 카메라 등록·수정. 조회는 위 Should | BE-8 |
| Could | A03·A04 | `/api/operator/buildings`, `/api/operator/units`, `/api/operator/users` | 건물·세대·주민 계정. Must 단계는 시드 | BE-8 |

### 8.3 상태 값 (서호진 파트 초안)

화면에 보여 줄 상태는 DB 컬럼에서 계산해 enum 하나로 내려줍니다. FE가 여러 컬럼을 조합하지 않아도 되게 하기 위해서입니다.

**카메라 수신 상태** (`connection_status`, A02·A05) (A02·A05를 구현하지 않아 쓰는 API 없음)

위 줄부터 차례로 판단합니다. 한 번도 heartbeat가 없는 카메라도 `health_status` 기본값은 `NORMAL`이라 `NOT_CONNECTED`를 먼저 봐야 합니다.

| 값 | 조건(`camera` 테이블) | 화면 |
|---|---|---|
| `NOT_CONNECTED` | `last_heartbeat_at`이 NULL (한 번도 heartbeat 없음) | 미연결. 알림 없음(D-10) |
| `NORMAL` | `health_status = 'NORMAL'` | 연결됨 |
| `DOWN` | `health_status = 'DOWN'`. `down_reason`(`VIDEO_STALLED` 영상 수신 중단 / `WORKER_SILENT` 워커 통신 중단)을 함께 줌 | 수신 중단 |

마지막 수신 시각은 `last_frame_at`을 줍니다.

**텔레그램 연결 상태** (`status`, U07 `GET /api/me/telegram`, U02 `GET /api/me/home`의 `telegram`)

위 줄부터 차례로 판단합니다. "최근 코드"는 그 사용자의 `telegram_link_code` 중 가장 늦게 만든 것입니다.

| 값 | 조건 | 화면 |
|---|---|---|
| `LINKED` | `users.telegram_chat_id`가 있음 | 연결됨 |
| `PENDING` | 최근 코드가 미사용이고 만료 전 | 연결 대기 |
| `EXPIRED` | 최근 코드가 미사용이고 만료됨 | 연결 시간 지남, 봇 열기 다시 |
| `NOT_LINKED` | 그 밖의 경우(코드가 없음, 연결했다가 해제함) | 미연결 |

### 8.4 참고

- **`/report` 분리 이유:** 공통 규약 초안은 `/response` 하나로 응답 3종과 오탐 신고를 같이 받습니다. 정상은 신고 제출 때만 저장되고(D-06) 본문과 오류(`REPORT_ALREADY_EXISTS`)가 달라서 신고를 `/report`로 나눴습니다. BE-2(#55)에서 분리로 확정했습니다.

## 9. 정할 것

각자 상세 작성에 들어가기 전에 정합니다.

- [x] 개인 열람 기록(남주연): 상세 조회(`GET /api/events/{event_id}`) 때 자동 기록하고 응답의 `my_view`에 담음. 열람은 확인 상태를 바꾸지 않음(D-08). #55
- [x] 텔레그램 연결 코드 유효기간, 재발급 시 이전 코드 무효 여부(서호진): 유효기간 10분, 한 번만 사용, 다시 발급하면 이전 미사용 코드는 무효. 이미 연결된 상태면 `409 TELEGRAM_ALREADY_LINKED`
- [x] 주민 계정 초기 비밀번호 방식(남주연): A04 계정 발급 화면은 Could라 MVP에서 구현하지 않습니다. 계정은 기본 시드(`db/seed-base`)로 만들고, 시드 공통 비밀번호는 배포 DB에 처음 적용한 직후 서버에서 UPDATE로 바꾸며 `token_version`을 올립니다(BE-5, `V1_1__seed_base.sql` 머리말). BE-8
- [x] 감시영역 생성 API를 둘지 시드로만 넣을지(남주연): 생성·수정·조회 API를 둡니다(`/api/operator/zones`, A06 Should, 구현은 BE-8 두 번째 PR). Must 단계는 시드로 응답합니다.
    - **삭제 API는 두지 않습니다.** `event.zone_id`가 `zone`을 참조하는 FK(`fk_event_zone`)라서 이벤트가 한 번이라도 생긴 영역은 DB가 삭제를 막습니다. 지우려면 이벤트·응답·신고·판정 이력까지 같이 지워야 해서 MVP에서는 다루지 않고, 쓰지 않는 영역은 수정으로 정리합니다. 필요해지면 '사용 중지' 상태 컬럼(새 마이그레이션) 등을 따로 논의합니다
    - `zone_id`는 운영자가 입력합니다(워커 로그·로컬 설정과 같은 읽을 수 있는 id, 예 `zone-201-door`). 이미 있으면 `409 ZONE_ALREADY_EXISTS`(6.3)
    - 세대 전용(`PRIVATE`) 영역의 대상 세대는 1개 이상이며 여러 세대를 고를 수 있습니다(다중 선택, D-04, tables.md 3.7). 공용(`COMMON`)은 세대를 지정하지 않습니다
- [x] 신고 사유 enum 값(남주연): `schema.sql` CHECK의 `RESIDENT_ENTRY`(입주민·가족 출입), `VISITOR_DELIVERY`(방문객·배달·택배), `MAINTENANCE`(시설 점검·관리 작업), `OTHER`(기타) 4개로 확정. #55
- [x] 클립 상태(남주연): `clip_status`(`PREPARING`·`READY`·`EXPIRED`) + `clip_url` + `clip_url_expires_at`. DB 컬럼(`clip_key`·`clip_deleted_at`)에서 계산. #55
- [x] A03 운영 상태는 화면에서 뺍니다(남주연 확인): `building` 테이블에 상태 컬럼이 없고 화면 정의서 v0.6도 '운영 상태 항목 제외'입니다. BE-8
- [x] 오탐 신고 경로(남주연): `/report`로 분리. `NORMAL` 응답과 신고를 한 트랜잭션으로 저장하고 `/response`는 `SUSPICIOUS`·`UNSURE`만 받음. #55
- [x] 내보내기 응답 형식(남주연): ZIP 하나(`events.json` 또는 `events.csv` + 학습 동의한 클립 `clips/<event_id>.mp4`). 필드 이름은 화면 정의서 8.1 기준. #55
- [x] U02·A02 현황 API 담당: 서호진(10/23 BE 합의). U02는 BE-14(#90)에서 구현하며 카메라 수신 상태는 끊김 판단이 없어 넣지 않고 텔레그램 연결 상태를 줌. A02는 작업 명세 미배정
- [x] U03 목록 담당(BE-12, #78): 이벤트 수신(BE-4)의 영역–세대 매핑 조회를 그대로 쓸 수 있어 서호진 담당(10/23 BE 합의). A07(Should)은 BE-8에 두고 Must 완료 후 필요하면 담당을 다시 조정합니다. 작업 명세는 강원모가 반영
- [ ] `repeat_analysis` 필드 모양과 결과 저장 위치(서호진, BE-11): #45에서 "반복 분석 결과 저장 위치는 BE-11에서 정함"으로 남겨 둠. Should라 Must 명세가 끝난 뒤 정하며 그 전까지 상세 응답에는 `null`로 둠
- [x] 현재 응답·신고·검토 상태 계산(서호진·남주연): U03 목록과 상세가 같은 기준으로 `confirmed`·`report_status`(신고 없으면 `null`)를 줌. 현재 응답은 `user_response`에서 id가 가장 큰 행. U03·U04의 주민 응답은 그 세대 사용자들의 응답 중 가장 최근 행(세대 기준, tables.md 3.10). 주민에게는 신고한 이벤트의 판정만 보임(D-06). #55