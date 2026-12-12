# 테이블 정의 (BE-6)

> 상태: **초안 (리뷰 요청)** · BE-6 (#25) · 작성 남주연 · 리뷰 서호진
> 기준: 결정 문서 v2.7 (10/18), 연동 계약 `docs/contracts.md` (COM-3), 서비스 아키텍처 v0.3 8장, 화면 목록 및 사용자 흐름 정의 v0.5
> 문서가 서로 다르면 결정 문서를 따르고, 워커 ↔ 백엔드 세부는 contracts.md를 따릅니다.

| 파일 | 내용 |
|---|---|
| `docs/tables.md` | 이 문서. 테이블별 컬럼·타입·키·인덱스와 근거 |
| `docs/erd.png` | ERD 그림 (원본 `docs/erd.mmd`, Mermaid) |
| `docs/schema.sql` | 이 문서와 같은 내용의 DDL (V1 시점 기준 문서). 앱이 적용하는 파일은 `backend/src/main/resources/db/migration/V1__schema.sql`(내용 같음). 이후 변경은 같은 폴더에 V2부터 추가 (BE-7). V2: `notification.level`(BE-13), V3: `notification.level` CHECK(BE-15) |
| `docs/schema-test.sh` | DDL 제약·인덱스 검증 테스트 (80개 항목) |

---

## 1. 공통 규칙

| 항목 | 규칙 | 근거 |
|---|---|---|
| DB | **MySQL 8.4 LTS**, InnoDB, `utf8mb4`. CHECK 제약을 쓰므로 8.0.16 이상이어야 함 | D-13, D-14 |
| 시각 | `DATETIME`(초 단위). 한국 시간 그대로 저장하고, API에서 `+09:00`을 붙여 주고받음 | contracts 1.2 |
| 시간대 | `DEFAULT CURRENT_TIMESTAMP` 컬럼(`created_at`·`updated_at`·`received_at`·`next_attempt_at` 등)은 **MySQL 세션 시간대**를 따름. Docker MySQL·RDS 기본은 UTC라 그대로 두면 앱이 넣은 `started_at`(KST)과 9시간 어긋남 → JDBC URL에 `connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true`를 넣고 `SELECT NOW(), @@session.time_zone;`으로 확인 (BE-7, 배포는 BE-5) | 서호진 리뷰 |
| enum | `VARCHAR` + `CHECK`. JPA `@Enumerated(EnumType.STRING)`과 맞춤. MySQL `ENUM` 타입은 값 추가 때 ALTER가 필요해서 쓰지 않음 | — |
| PK | 건물·세대·사용자 등 서비스가 만드는 것은 `BIGINT AUTO_INCREMENT`. 카메라·영역은 contracts의 문자열 id(`cam-01`, `zone-201-door`)를 그대로 PK로 씀. 이벤트는 워커가 만든 UUID v4 문자열 | contracts 1.4, 3.4 |
| 테이블명 | 사용자 테이블은 `users`. `user`는 H2·PostgreSQL 예약어라서 피함 | — |
| 삭제 | 외래 키는 모두 기본값(RESTRICT). 지워야 할 데이터는 클립 파일뿐이며 행은 남김 | D-11 |
| 앱에서 검증 | 테이블을 넘나드는 규칙은 CHECK로 못 걸어서 서비스 코드에서 검증. 아래 표의 *앱* 표시 | — |

> **NULL 주의:** MySQL CHECK는 결과가 NULL이면 통과로 봅니다. 그래서 NULL이 될 수 있는 컬럼은 `IS NOT NULL`을 먼저 검사합니다(`camera.down_reason`에서 테스트로 발견해 고침).

### 1.1 설계 방침과 가정

**방침: 규칙은 가능한 한 DB 제약으로 막는다.** 4주 일정에서는 앱 코드에 버그가 생겨도 잘못된 데이터가 아예 저장되지 않는 쪽이, 규칙이 바뀔 때 스키마를 고치는 비용보다 이득이 크다고 판단했습니다. 대신 아래 가정이 깨지면 스키마도 같이 고쳐야 합니다.

| # | 가정 | 깨지면 |
|---|---|---|
| A1 | 카메라 하나는 보통 한 집 앞만 찍는다(MVP 시드는 영역당 세대 1개). 대상 세대는 영역의 `zone_unit` 매핑으로 정하며 영역 하나에 세대가 여러 개일 수 있다(D-04, 3.7). 응답·확인은 세대 단위, 신고는 이벤트당 최대 1건(D-07)이라 다른 세대가 먼저 신고하면 응답이 잠긴다(U03 openapi) | 세대별 신고가 필요해지면 `fp_report`의 `event_id` UK를 `(event_id, unit_id)`로 바꿔야 함 |
| A2 | MVP는 세대당 대표 계정 1개(D-09). 응답은 사용자 단위로 저장하고, 현재 응답은 세대별 가장 최근 행(3.10) | 테이블은 1:N이라 그대로 두되, 다인 세대 응답 규칙을 앱에 추가 |
| A3 | 판정은 재판정 없이 이벤트당 1회 (**확정**, 강원모 10/21) | `operator_verdict` UK를 풀고 판정 이력 테이블 추가 |
| A4 | enum 값(등급·행동·응답·판정·신고 사유)이 정해져 있다 | 값을 추가할 때마다 CHECK 제약을 ALTER. **신고 사유 4개는 아직 미확정**(5장 #6) |
| A5 | 스키마는 Flyway V1(`V1__schema.sql`, `schema.sql`과 같은 내용)으로 만든다 (BE-7) | JPA `ddl-auto`로 만들면 CHECK 제약이 전부 빠짐 (Hibernate는 CHECK를 생성하지 않음) |
| A6 | 테스트 DB도 MySQL이다 (BE-7: Testcontainers MySQL 8.4) | H2에서는 `REGEXP_LIKE`·`JSON` 등으로 `schema.sql`이 실패할 수 있음 |

### 1.2 DB가 못 막아서 앱에서 지켜야 하는 규칙

테이블을 넘나드는 규칙이라 CHECK로 걸 수 없습니다. 각 담당 작업에서 서비스 코드와 테스트로 지킵니다.

| 규칙 | 근거 | 지키는 곳 |
|---|---|---|
| 공용(COMMON) 영역에는 `zone_unit` 매핑을 만들지 않음 | D-04 | BE-8 감시영역 API |
| 이벤트의 `zone_id`가 그 `camera_id` 소속인지 검사 → `400 ZONE_CAMERA_MISMATCH` | contracts 1.3 | BE-4 이벤트 수신 |
| 신고가 생긴 이벤트에는 응답을 추가하지 않음. 이벤트 행을 `SELECT ... FOR UPDATE`로 잠근 뒤 신고 여부 확인 | D-06, D-07 | BE-10 응답 API |
| 신고(`fp_report`)는 같은 이벤트의 NORMAL 응답에만 연결. NORMAL 응답과 신고는 한 트랜잭션 | D-06 | BE-10 신고 API |
| 판정자(`operator_id`)는 OPERATOR 역할만 | D-02 | BE-8 판정 API |
| 판정 저장과 `fp_report.status = REVIEWED`를 한 트랜잭션으로 | D-06 | BE-8 판정 API |
| 텔레그램 연결 코드는 만료 전 한 번만 사용 (`used_at`) | 아키텍처 흐름 C | BE-9 텔레그램 계정 연결 |
| 5분 재발송 제한은 감지 시각(`started_at`) 기준으로, 같은 영역에서 **같은 등급(알림 작업을 만든 때의 등급)의 알림 작업이 생성된 이벤트**와 비교해 판단하고(3.13), 걸리면 알림 행을 만들지 않음 | D-10 | BE-4 알림 대상 결정, BE-13 등급 상향 |
| 동시에 들어온 이벤트가 서로의 알림 작업을 못 보고 5분 제한을 통과하지 않게, 영역 행을 `SELECT ... FOR UPDATE`로 잠근 뒤 READ COMMITTED에서 판단 (3.13). 등급 상향(PATCH)은 이벤트 행 → 영역 행 순서로 잠금 | D-10 | BE-4 이벤트 수신, BE-13 등급 상향 |
| 실제 의심 응답의 운영자 알림은 이벤트당 1회. 응답 저장과 같은 트랜잭션에서, 이벤트 행을 `SELECT ... FOR UPDATE`로 잠근 뒤 같은 `dedup_key` 행이 있는지 먼저 확인하고 없을 때만 만듦(유니크 위반으로 응답 저장이 롤백되지 않게, 3.13) | D-06, D-10 | BE-16 운영자 알림 |
| heartbeat는 카메라 수신 상태 컬럼만 UPDATE 한 문장으로 바꿈. 프레임을 받은 적이 있으면 null이 와도 `last_frame_at` 유지, `null_frame_since`는 프레임을 받은 적이 없을 때만 채움 (3.5) | contracts 3.5 | BE-18 카메라 heartbeat |

---

## 2. 전체 구조

![ERD](erd.png)

> 그림에는 키(PK·FK·UK)와 핵심 컬럼만 표시했습니다. 전체 컬럼은 3장을 보세요.
> 색: 파랑 = 사람·세대 · 초록 = 카메라·감시영역 · 주황 = 이벤트 · 보라 = 이벤트 이후 처리(열람·응답·신고·판정·알림)

| 관계 | 카디널리티 | 근거 |
|---|---|---|
| 건물 – 세대 | 1 : N | — |
| **세대 – 사용자** | **1 : N** (MVP는 세대당 대표 계정 1개로 운영) | D-09 |
| 카메라 – 감시영역 | 1 : N | contracts 3.4 |
| **감시영역 – 세대** | **N : M** (`zone_unit`). 공용 영역은 매핑 없음 | D-04 |
| 감시영역 – 이벤트 | 1 : N. 대상 세대는 이벤트에 저장하지 않고 매핑으로 정함 | D-05 |
| 이벤트 – 응답 | 1 : N (이력. 세대별 가장 최근 행이 그 세대의 현재 응답, 3.10) | D-06 |
| NORMAL 응답 – 오탐 신고 | 1 : 0..1. 이벤트 – 신고도 1 : 0..1 | D-06, D-07 |
| 이벤트 – 운영자 판정 | 1 : 0..1. 신고 건은 `event_id`로 신고와 연결 | D-06 |
| 이벤트 – 열람 | 1 : N (사용자별 1행) | D-08 |
| 이벤트·카메라·사용자 – 알림 작업 | 0..1 : N (유형에 따라 대상이 비어 있음) | D-10, 아키텍처 8장 |

**설계 전제:** 카메라 하나는 보통 한 집 앞만 찍습니다. 대상 세대는 `zone_unit`(N:M)으로 정하고, 영역에 세대가 여러 개면 응답은 세대별로, 신고는 이벤트당 1건입니다.

---

## 3. 테이블

표기: **PK** 기본 키 · **FK** 외래 키 · **UK** 유니크 · **NN** NOT NULL · [Should] Should 단계에서 쓰는 컬럼

### 3.1 `building` 건물

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | |
| name | VARCHAR(100) | NN | |
| address | VARCHAR(255) | | |
| created_at | DATETIME | NN, 기본 현재 시각 | |

### 3.2 `unit` 세대

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | |
| building_id | BIGINT | FK → building, NN | |
| name | VARCHAR(20) | NN | 예: `201호` |
| created_at | DATETIME | NN | |

- UK `(building_id, name)`: 같은 건물에 같은 호수 금지

### 3.3 `users` 사용자 (D-02, D-09)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | |
| unit_id | BIGINT | FK → unit | 운영자는 NULL |
| role | VARCHAR(10) | NN, CHECK | `RESIDENT` \| `OPERATOR` |
| login_id | VARCHAR(50) | NN, UK | 운영자가 발급 (회원가입 없음) |
| password_hash | CHAR(60) | NN | BCrypt |
| token_version | INT | NN, 기본 0, CHECK ≥ 0 | JWT에 담아 요청마다 비교. 올리면 기존 토큰이 모두 무효 |
| telegram_chat_id | BIGINT | UK | 텔레그램 연결 시 저장, 해제 시 NULL. 한 텔레그램 계정은 한 사용자에만 연결 |
| telegram_linked_at | DATETIME | | chat_id와 함께만 존재 (CHECK) |
| caution_alert_enabled | BOOLEAN | NN, 기본 FALSE | [Should] U07 주의 알림 수신. 기본 OFF (D-10). 주민이 `PATCH /api/me/settings`로 바꿈(BE-14). 켜면 CAUTION 이벤트도 알림 대상(D-10, BE-4 알림 대상 결정), SUSPECT는 이 값과 관계없음 |
| created_at / updated_at | DATETIME | NN | |

- CHECK: `RESIDENT`면 `unit_id` 필수, `OPERATOR`면 `unit_id` NULL

### 3.4 `telegram_link_code` 텔레그램 연결 코드 (아키텍처 흐름 C)

> 텔레그램 계정 연결은 서호진 담당(작업 명세 BE-9)이며, 이 구조를 그대로 씁니다(서호진 리뷰).

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| code | VARCHAR(64) | PK, CHECK `^[A-Za-z0-9_-]{1,64}$` | t.me 딥링크 `start` 파라미터 제한과 맞춤 |
| user_id | BIGINT | FK → users, NN | 코드를 발급받은 사용자 |
| created_at | DATETIME | NN | |
| expires_at | DATETIME | NN, CHECK > created_at | 발급 후 10분(api-conventions 9장) |
| used_at | DATETIME | | 연결에 쓰거나 무효로 만든 시각. 다시 발급하거나 연결을 해제·취소하면 그 사용자의 미사용 코드에 기록해 무효로 함(그래서 미사용 코드는 사용자당 최대 1개). 기록된 코드는 다시 쓸 수 없음(*앱*, BE-9) |

### 3.5 `camera` 카메라 (contracts 3.4~3.6, D-10, D-16)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | VARCHAR(64) | PK | 워커가 쓰는 `camera_id` |
| building_id | BIGINT | FK → building, NN | |
| name | VARCHAR(100) | NN | |
| stream_url | VARCHAR(500) | | RTSP 주소. 워커용이며 주민·운영자 API에는 내보내지 않음 |
| width / height | INT | NN, CHECK > 0 | 원본 해상도. 워커가 정규화 좌표에 곱함 |
| config_updated_at | DATETIME | NN | 영역이 바뀌면 갱신 → 카메라 설정 응답의 `updated_at` |
| snapshot_key | VARCHAR(255) | | [Should] 마지막 스냅샷 1장의 저장소 키 |
| snapshot_captured_at | DATETIME | | [Should] |
| last_heartbeat_at | DATETIME | | [Should] 마지막 heartbeat를 **서버가 받은 시각**(초 단위). NULL이면 한 번도 연결된 적 없음 → '미연결' 표시만 |
| last_frame_at | DATETIME | | [Should] 워커가 보낸 마지막 프레임 시각(KST). 워커 재시작 후 null이 와도 이전 값 유지. 값이 오면 서버 시각보다 미래이거나 저장된 값보다 과거여도 그 값으로 바꿈 |
| null_frame_since | DATETIME | | [Should] 첫 프레임 전 null heartbeat를 처음 받은 시각 (5분 판단 기준). 프레임을 받은 적이 없을 때만 채우고 null이 이어지면 처음 값 유지, 프레임 시각이 오면 NULL로 지움 |
| last_fps | DECIMAL(5,2) | | [Should] 받은 `fps`를 소수 둘째 자리로 반올림. null이 오면 NULL |
| worker_version | VARCHAR(30) | | [Should] 받은 값 |
| health_status | VARCHAR(10) | NN, 기본 `NORMAL`, CHECK | [Should] `NORMAL` \| `DOWN`. 같은 장애 동안 알림을 반복하지 않기 위한 상태 |
| down_reason | VARCHAR(20) | CHECK | [Should] `VIDEO_STALLED`(영상 수신 중단) \| `WORKER_SILENT`(워커 통신 중단). DOWN일 때만 |
| health_changed_at | DATETIME | | [Should] |
| created_at | DATETIME | NN | |

> 수신 상태 컬럼은 카메라 끊김 감지(BE-18 #107, 서호진)용이며 `camera` 테이블에 둡니다.
> heartbeat 수신(`POST /api/cameras/{camera_id}/heartbeat`)은 `last_heartbeat_at`·`last_frame_at`·`null_frame_since`·`last_fps`·`worker_version`만 UPDATE 한 문장으로 바꾸고 엔티티로 읽어 고치지 않습니다(*앱*). `last_frame_at`과 `fps` 중 하나만 null이어도 받은 그대로 저장합니다. `health_status`·`down_reason`·`health_changed_at`은 끊김 판단(1분 점검)에서 바꿀 컬럼이며 아직 구현 전이라 기본값 그대로입니다.
> 수신 상태 컬럼 8개(`last_heartbeat_at`~`health_changed_at`)는 `Camera` 엔티티에서 `insertable = false, updatable = false`라 엔티티 저장(영역 생성·수정의 `config_updated_at` 갱신 등)에 들어가지 않습니다. 영역 수정도 camera 행을 `FOR UPDATE`로 읽은 뒤 `config_updated_at`을 올립니다(*앱*, BE-21 #114).

### 3.6 `zone` 감시영역 (D-04, D-16)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | VARCHAR(64) | PK | 워커가 쓰는 `zone_id` |
| camera_id | VARCHAR(64) | FK → camera, NN | |
| name | VARCHAR(100) | NN | 화면 위치 이름 (예: 201호 현관) |
| type | VARCHAR(10) | NN, CHECK | `PRIVATE`(세대 전용) \| `COMMON`(공용) |
| rect_x / rect_y / rect_width / rect_height | DECIMAL(5,4) | NN, CHECK | 0~1 정규화, 좌상단 원점. 프레임 밖으로 나가지 않음, 넓이 > 0 |
| door_lock_x / door_lock_y | DECIMAL(5,4) | CHECK | `door_lock_point`. 둘 다 있거나 둘 다 없음. **PRIVATE는 필수**, COMMON은 선택 |
| created_at / updated_at | DATETIME | NN | |

- 좌표를 DECIMAL로 둔 이유: `rect_x + rect_width <= 1` 같은 경계 검사가 부동소수 오차 없이 정확합니다. API에서는 숫자(JSON number)로 주고받습니다.

### 3.7 `zone_unit` 영역–세대 매핑 (D-04, N : M)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| zone_id | VARCHAR(64) | PK①, FK → zone | |
| unit_id | BIGINT | PK②, FK → unit | |
| created_at | DATETIME | NN | |

- 인덱스 `(unit_id, zone_id)`: 세대 → 영역 방향 조회 (세대별 이벤트 목록, 주민 접근 권한 확인)
- *앱*: COMMON 영역에는 매핑을 만들지 않음 (BE-8 검증). A06은 다중 선택 지원 (D-04)

### 3.8 `event` 이벤트 (D-05, contracts 2장·3.1~3.3)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | CHAR(36) | PK, CHECK UUID v4 | 워커가 만든 `event_id`. 같은 값 재전송은 PK 중복 → 저장·알림 반복 없음 |
| camera_id | VARCHAR(64) | FK → camera, NN | |
| zone_id | VARCHAR(64) | FK → zone, NN | *앱*: 영역이 이 카메라 소속인지 검사 → `400 ZONE_CAMERA_MISMATCH` |
| level | VARCHAR(10) | NN, CHECK | `CAUTION` \| `SUSPECT`. PATCH로 CAUTION → SUSPECT만 바뀜(내리지 않음, contracts 3.2) |
| action | VARCHAR(20) | NN, CHECK | contracts 4장 5종 모두 허용 (Must는 `INTRUSION_ATTEMPT`만 옴). 등급 상향 때만 바뀜 |
| status | VARCHAR(10) | NN, 기본 `OPEN`, CHECK | `OPEN` \| `ENDED`. `ENDED` ⇔ `ended_at` 있음 |
| started_at | DATETIME | NN | 조건 충족 구간의 첫 구간 시작. **5분 재발송 제한의 기준 시각** (D-10) |
| ended_at | DATETIME | CHECK ≥ started_at | 마지막 감지 시각. PATCH로 한 번만 |
| received_at | DATETIME | NN, 기본 현재 시각 | 백엔드 수신 시각. 알림 발송 지연 측정(`notification.sent_at`과 비교)에 씀. 알림의 'N분 전'은 발송 시각 − `started_at`(D-10 v2.13) |
| confidence | DECIMAL(4,3) | NN, CHECK 0~1 | 운영자 화면에만 표시 |
| model_version | VARCHAR(50) | NN | |
| debug | JSON | | 검증·표시하지 않음 |
| clip_key | VARCHAR(255) | | 저장소 내부 키. API에는 만료되는 재생 URL로만 나감 (contracts의 `clip_url`) |
| clip_started_at / clip_ended_at | DATETIME | | `started_at − 5초` / `ended_at + 5초` |
| clip_size_bytes | INT | | 50MB 초과는 업로드 단계에서 413 |
| clip_uploaded_at | DATETIME | | `clip_key`와 함께만 존재 (CHECK). 재업로드 시 덮어씀 |
| clip_deleted_at | DATETIME | | [Should] 30일 보관 후 파일을 지운 시각. 행과 `clip_key`는 남김 (D-11). 1시간마다 도는 작업이 `clip_uploaded_at`부터 30일이 지난 클립을 지우고 기록(BE-19, `CLIP_RETENTION_MODE=delete`일 때만. 기본 `off`). 다시 올리면 NULL로 돌아감 |
| operator_checked_at / operator_checked_by | DATETIME / BIGINT | FK → users | 운영자 확인. 주민 확인 상태와 별도 (D-08, A07). 둘이 함께 존재 |
| updated_at | DATETIME | NN | |

- **클립 상태는 컬럼으로 두지 않습니다.** `clip_key`가 NULL이면 '클립 준비 중', `clip_deleted_at`이 있으면 '보관 만료'로 판단합니다. 상태값을 따로 두면 두 값이 어긋날 수 있어서입니다.
- **실제 의심 응답의 운영자 알림 여부**(아키텍처 8장)는 이벤트 컬럼 대신 `notification`의 `dedup_key` 유니크로 보장합니다(3.13).
- 이벤트 갱신 이력 테이블은 두지 않습니다. 바뀌는 값은 `ended_at`·`confidence`·(Should) 등급 상향(`level`·`action`, contracts 3.2)뿐이고 워커 로그에 남습니다. 아키텍처 v0.3 8장 'ERD에서 결정할 것'에 대한 결정입니다.

### 3.9 `event_view` 열람 기록 (D-08)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| event_id | CHAR(36) | PK①, FK → event | |
| user_id | BIGINT | PK②, FK → users | 주민·운영자 공용. 운영자 열람 = A07 진입 |
| first_viewed_at | DATETIME | NN | 처음 연 시각 (화면의 `viewed_at`) |
| last_viewed_at | DATETIME | NN, CHECK ≥ first | 다시 열면 갱신 |

- 열람은 응답 상태(미확인/확인 완료)를 바꾸지 않습니다.
- 상세 API(`GET /api/events/{event_id}`, BE-10)가 `INSERT ... ON DUPLICATE KEY UPDATE`로 기록합니다. 처음이면 두 시각을 같은 값으로 넣고, 다시 열면 `last_viewed_at`만 `GREATEST(기존, 지금)`으로 갱신합니다. 같은 사용자가 두 탭에서 동시에 처음 열어도 행은 1개입니다.
  - 저장한 값은 잠금 조회(`SELECT ... FOR UPDATE`)로 읽습니다. 같은 초에 두 번 열면 뒤 요청의 UPDATE는 값이 같아 행을 바꾸지 않고, REPEATABLE READ의 일반 조회는 앞부분에서 만든 스냅샷을 써서 앞 요청이 커밋한 행이 보이지 않기 때문입니다.

### 3.10 `user_response` 사용자 응답 이력 (D-06, D-08)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | 같은 이벤트에서 **그 세대 사용자들의 응답 중 id가 가장 큰 행이 그 세대의 현재 응답**(D-06 세대 단위). 같은 초에 두 번 바꿔도 순서가 정해짐 |
| event_id | CHAR(36) | FK → event, NN | |
| user_id | BIGINT | FK → users, NN | 응답은 사용자 단위로 저장 |
| response | VARCHAR(10) | NN, CHECK | `NORMAL` \| `SUSPICIOUS` \| `UNSURE` |
| created_at | DATETIME | NN | |

- 인덱스 `(event_id, id)`: 현재 응답 조회. 세대 기준이라 `users`와 join해 `u.unit_id = ?` 조건을 더함
  ```sql
  SELECT r.* FROM user_response r JOIN users u ON u.id = r.user_id
  WHERE r.event_id = ? AND u.unit_id = ? ORDER BY r.id DESC LIMIT 1
  ```
  - 영역 하나에 세대가 여러 개일 수 있어(#70) 이벤트 전체에서 가장 큰 행을 쓰면 다른 세대 응답이 섞임. U03·U04는 세대 기준(`UnitEventStatusReader`), A07은 이벤트 기준(현재 구현)
  - 신고(3.11)는 이벤트당 1건이라 이벤트 단위. 다른 세대가 먼저 신고하면 우리 세대는 응답할 수 없어 확인 완료가 되지 않음(한계)
- *앱* 규칙
  - `NORMAL`은 U05 신고 제출 시 신고와 **같은 트랜잭션**에서만 저장합니다. 제출하지 않으면 아무것도 저장하지 않습니다.
  - 신고가 생긴 뒤에는 응답을 추가하지 않습니다(잠금). 동시 요청을 막으려고 이벤트 행을 `SELECT ... FOR UPDATE`로 잠근 뒤 신고 여부를 확인합니다.
  - 확인 완료(D-08)는 '그 세대 사용자의 응답이 있음'으로 판단합니다.

### 3.11 `fp_report` 오탐 신고 (D-06, D-07, D-11)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | |
| event_id | CHAR(36) | FK → event, NN, **UK** | 이벤트당 1회. 여러 기기 동시 제출도 DB가 막음 → `409` |
| response_id | BIGINT | FK → user_response, NN, **UK** | NORMAL 응답 1 : 신고 0..1. **신고자 = 그 응답의 user_id** (*앱*: NORMAL 응답만 연결) |
| reason | VARCHAR(20) | NN, CHECK | 화면 문서 U05 사유 4종. 아래 코드명은 BE-2에서 확정 |
| detail | TEXT | | 선택 설명 (내보내기 `report_memo`) |
| training_consent | BOOLEAN | NN, 기본 FALSE | 학습 활용 동의. 미동의 신고는 운영자 검토에만 씀 |
| status | VARCHAR(10) | NN, 기본 `PENDING`, CHECK | `PENDING`(검토 대기) \| `REVIEWED`(검토 완료). 판정 저장과 같은 트랜잭션에서 바꿈 |
| created_at | DATETIME | NN | 접수 시각 |

| reason 코드 (제안) | 화면 표시 (U05) |
|---|---|
| `RESIDENT_ENTRY` | 입주민·가족 출입 |
| `VISITOR_DELIVERY` | 방문객·배달·택배 |
| `MAINTENANCE` | 시설 점검·관리 작업 |
| `OTHER` | 기타 |

- `status`를 둔 이유: 판정 유무로도 알 수 있지만, 그러면 신고 대기 목록이 `LEFT JOIN ... IS NULL`이 되어 인덱스 하나로 정렬까지 처리하기 어렵습니다.

### 3.12 `operator_verdict` 운영자 판정 (D-06, D-12)

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | |
| event_id | CHAR(36) | FK → event, NN, **UK** | 이벤트 1 : 판정 0..1. A08 신고 건은 필수, A07 일반 이벤트는 선택. `report_id`는 두지 않음 |
| operator_id | BIGINT | FK → users, NN | *앱*: OPERATOR만 |
| verdict | VARCHAR(20) | NN, CHECK | `FALSE_POSITIVE` \| `TRUE_POSITIVE` \| `INCONCLUSIVE` |
| note | TEXT | NN, CHECK 공백 아님 | 판정 근거 필수 (내보내기 `decision_basis`) |
| created_at | DATETIME | NN | 판정 시각 (내보내기 `reviewed_at`, '판정 완료' 기준) |

- **재판정은 없습니다(확정, 강원모 10/21).** 판정은 이벤트당 1행이고 저장하면 잠기며, 판정 이력 테이블은 두지 않습니다. 운영자가 한 명이고 판정이 내보내기(D-12)로 학습 라벨이 되기 때문에 한 번 정하면 바뀌지 않는 것이 안전합니다. 화면 정의서의 '변경 이력' 항목은 빼기로 했습니다.

### 3.13 `notification` 알림 작업·발송 기록 (D-10, contracts 5장, 아키텍처 7·8장)

이벤트 저장·등급 상향(또는 응답 저장)과 **같은 트랜잭션**에서 `PENDING` 행을 넣고(Transactional Outbox), 발송 작업자가 읽어서 보냅니다. 발송 기록 테이블을 따로 두지 않고 이 행에 결과를 남깁니다.

| 컬럼 | 타입 | 키·제약 | 설명 |
|---|---|---|---|
| id | BIGINT | PK, AUTO_INCREMENT | |
| type | VARCHAR(30) | NN, CHECK | 아래 표 |
| level | VARCHAR(10) | CHECK | 알림 작업을 만든 때의 등급 `CAUTION` \| `SUSPECT`. `RESIDENT_INTRUSION`만 값이 있고 운영자 알림(`OPERATOR_SUSPICIOUS` 등)은 NULL. 5분 재발송 제한 비교와 알림 제목에 씀(이벤트 등급은 상향으로 바뀔 수 있음). V2에서 NULL 허용으로 추가하고 기존 행은 이벤트 등급으로 채움. V3에서 남은 빈 행을 한 번 더 채우고 CHECK(`ck_notification_level`)를 겁니다: `RESIDENT_INTRUSION`이면 필수, 값은 `CAUTION`·`SUSPECT`만 |
| event_id | CHAR(36) | FK → event | 유형에 따라 필수 (CHECK) |
| camera_id | VARCHAR(64) | FK → camera | 카메라 중단·복구 알림에 필수 (CHECK) |
| recipient_user_id | BIGINT | FK → users | 주민 알림일 때만 |
| chat_id | BIGINT | NN | **실제로 보낸 수신처**. 주민은 그 시점의 `users.telegram_chat_id`, 운영자는 행을 만들 때의 설정값(`TELEGRAM_OPERATOR_CHAT_ID`, 발송 때 다시 읽지 않음, BE-16) |
| status | VARCHAR(10) | NN, 기본 `PENDING`, CHECK | `PENDING` \| `SENT` \| `FAILED`. `SENT` ⇔ `sent_at` 있음 |
| attempt_count | INT | NN, 기본 0 | `sendMessage`를 부른 횟수(결과와 관계없이, 진단용). 이 횟수로 `FAILED`가 되지는 않음 |
| next_attempt_at | DATETIME | NN | 다음 시도 시각 (재시도 간격) |
| sent_at | DATETIME | | 텔레그램 접수 성공 시각. `received_at`과 빼서 발송 지연 측정 |
| last_error | VARCHAR(500) | | |
| dedup_key | VARCHAR(100) | **UK** | 같은 작업이 두 번 생기지 않게 함 (아래) |
| created_at | DATETIME | NN | |

| type | 대상 | dedup_key |
|---|---|---|
| `RESIDENT_INTRUSION` | event + recipient_user | `RESIDENT_INTRUSION:<event_id>:<user_id>:<level>` (V2 이전 행은 끝에 등급 없음) |
| `OPERATOR_SUSPICIOUS` [Should] (BE-16) | event | `OPERATOR_SUSPICIOUS:<event_id>` → **실제 의심 응답 운영자 알림 이벤트당 1회**를 DB가 보장 |
| `OPERATOR_CAMERA_DOWN` [Should] | camera | NULL (장애마다 새로 생김. 반복 방지는 `camera.health_status`) |
| `OPERATOR_CAMERA_RECOVERED` [Should] | camera | NULL |

- **상태 전이**: 일시적 실패(네트워크·5xx)·429·봇 토큰 오류(401·404)는 `PENDING`을 유지하고 `next_attempt_at`을 미룹니다. `FAILED`는 최종 실패(400·봇 차단 403), 연결 해제, 24시간이 지난 경우(주민 알림은 `started_at`, 운영자 알림은 `created_at`부터)뿐입니다. 발송 작업자는 `status = 'PENDING' AND next_attempt_at <= 지금`만 조회합니다(`idx_notification_pending`).
- **재시도 (BE-9)**: 일시적 실패(네트워크·5xx, 발송 중 409)는 알림 하나의 실패가 아니라 텔레그램 쪽 장애로 봅니다. 알림은 `PENDING` 그대로 두고 발송 작업자 전체가 연속 장애 횟수에 따라 30초·1분·2분·5분 쉬며(그 뒤는 5분 유지), 한 건이라도 성공하면 처음(30초)으로 돌아갑니다. 429는 `retry_after`, 봇 토큰 오류(401·404)는 1분 동안 작업자 전체가 쉽니다. 쉬게 만든 행은 쉬는 시각 + 1초, 묶음의 남은 행은 쉬는 시각으로 미뤄서 실패한 행이 다음 묶음의 맨 뒤로 갑니다. 횟수로 `FAILED`가 되지 않으므로 장애가 길어져도 풀리면 쌓인 알림이 나갑니다(D-10 v2.13). 403(봇 차단)은 `FAILED`이고 연결을 자동으로 해제하지 않습니다.
- **24시간 정리 (BE-9, BE-22, D-10)**: 24시간이 넘도록 못 보낸 `PENDING`은 발송 직전 확인에서 보내지 않고 `FAILED`로 둡니다. 정확히 24시간이면 보냅니다. 주민 알림은 이벤트 감지 시각(`started_at`)부터 셉니다(`last_error` "감지 후 24시간 안에 보내지 못함"). 워커 장애로 이벤트가 늦게 도착해 알림 작업이 뒤늦게 만들어져도 오래전 일을 알리지 않기 위해서입니다. 운영자 알림(`OPERATOR_SUSPICIOUS`)은 알림 작업을 만든 시각(`created_at`)부터 셉니다(`last_error` "응답 알림을 만든 뒤 24시간 안에 보내지 못함"). 주민은 신고 전까지 언제든 응답할 수 있어서, 감지 후 24시간이 지나 들어온 실제 의심 응답도 운영자에게 알리기 위해서입니다. 예약한 행 안에서 판단하므로 다른 작업자가 보내는 중인 행은 바꾸지 않습니다.
- **발송 작업자의 예약 (BE-9)**: `SELECT ... FOR UPDATE SKIP LOCKED LIMIT 20`으로 가져와 `next_attempt_at`을 지금 + 2분으로 미뤄(예약) 커밋한 뒤 트랜잭션 밖에서 보냅니다. 결과는 `PENDING`이고 `next_attempt_at`이 예약 시각 그대로인 행만 바꿔서, 예약이 풀려 다른 작업자가 다시 잡은 행은 덮어쓰지 않습니다. 시각은 컬럼 정밀도(초)에 맞게 잘라 씁니다. 서버가 보내는 중에 죽으면 2분 뒤 다시 잡히고, 텔레그램이 이미 받은 뒤였다면 한 번 더 갈 수 있습니다.
- **`last_error`**: 텔레그램 오류 설명이나 "텔레그램 연결 해제됨"·"감지 후 24시간 안에 보내지 못함"·"응답 알림을 만든 뒤 24시간 안에 보내지 못함"만 넣고(403은 앞에 "봇 차단: "을 붙여 알림이 안 가는 세대를 찾을 수 있게 함) 토큰·`chat_id`는 넣지 않습니다(500자에서 자름). 성공해도 지우지 않아 재시도 뒤 성공한 것을 알 수 있습니다.
- **발송 직전 수신처 확인**: 행을 만들 때 `chat_id`를 복사해 두고, 보내기 직전에 `users.telegram_chat_id`를 다시 읽습니다. NULL(연결 해제)이면 보내지 않고 `FAILED`, 바뀌었으면 현재 값으로 보냅니다. 주민 알림만 해당합니다. 운영자 알림은 행의 `chat_id`(만들 때의 설정값)로 보냅니다(BE-16, 문서 근거 없음: 설정은 재시작해야 바뀌어서 다시 읽지 않음).
- **5분 재발송 제한(D-10)**: 같은 영역에서 감지 시각(`started_at`) 앞뒤 5분 안에 **같은 등급의 알림 작업이 생성된 이벤트**가 있는지로 판단합니다(`event`와 `notification`을 조인, 알림 상태(발송 대기·성공·실패)와 관계없이). "직전 이벤트"와 비교하면 3분 간격으로 감지가 이어질 때 첫 알림 뒤로 알림이 전혀 가지 않기 때문입니다. 앞뒤를 보는 이유는 지연 도착 이벤트 때문입니다. 경계는 제외하므로 정확히 5분 차이면 발송합니다(contracts 5장). 등급은 알림 작업을 만든 때의 등급(`level`)입니다. 이벤트 등급으로 비교하면 CAUTION 알림 뒤 상향된 이벤트가 CAUTION 비교에서 빠져 근처의 새 CAUTION 이벤트에 다시 알림이 가기 때문입니다. 주민 알림은 `level`이 항상 있습니다(V3 CHECK). 등급 상향 알림도 그 이벤트의 `started_at`으로 비교합니다(한계는 contracts 5장). 인덱스 `idx_event_zone_started`로 영역·감지 시각 범위의 이벤트를 찾고 `idx_notification_event`로 그 이벤트의 알림 행에서 등급을 확인합니다. (결정 문서 v2.9 D-10으로 확정)
- **동시 요청 처리(BE-4)**: 이벤트 생성은 먼저 그 영역 행을 `SELECT ... FOR UPDATE`로 잠그고 READ COMMITTED 트랜잭션에서 5분 제한을 판단합니다. 같은 영역의 이벤트 생성이 한 줄로 처리되고, 잠금을 기다린 요청도 앞 요청이 커밋한 알림 작업을 보므로 알림 작업이 두 번 생기지 않습니다(MySQL 기본인 REPEATABLE READ에서는 첫 조회 시점으로 결과가 고정되어 못 볼 수 있음). 이벤트 갱신(PATCH)은 이벤트 행을 `SELECT ... FOR UPDATE`로 잠급니다. 등급 상향(PATCH)은 이벤트 행을 잠근 뒤 영역 행을 잠가(이벤트 → 영역 순서) 같은 영역의 이벤트 생성과 한 줄로 처리합니다. 영역 → 이벤트 순서로 잠그는 곳은 없어 교착이 생기지 않습니다.
- **`dedup_key` 중복 처리**: 응답을 다시 SUSPICIOUS로 바꿔 키가 겹쳐도 사용자 응답 저장이 롤백되지 않게 중복을 멱등하게 처리합니다. CHECK까지 무시하는 `INSERT IGNORE`는 쓰지 않습니다.
- **운영자 실제 의심 응답 알림 (BE-16, D-06, D-10)**: 저장한 응답이 `SUSPICIOUS`일 때(처음이든 바꿨든) 응답 저장과 같은 트랜잭션에서 만듭니다. 응답 저장은 이벤트 행을 먼저 `SELECT ... FOR UPDATE`로 잠그므로, 같은 `dedup_key` 행이 있는지 먼저 확인하고 없을 때만 넣습니다. 잠금을 기다린 요청은 앞 요청이 커밋한 행을 보므로(잠금 뒤 첫 일반 조회에서 스냅샷이 만들어짐) 동시에 응답해도 1행이고, 유니크 위반 예외로 응답 저장이 롤백되지 않습니다. `SUSPICIOUS` → `UNSURE` → `SUSPICIOUS`, 같은 세대 다른 사용자, 다른 세대의 응답도 1회입니다. `recipient_user_id`·`level`은 NULL입니다. 5분 재발송 제한은 적용하지 않고, 5분 비교 대상(`RESIDENT_INTRUSION`)에도 들어가지 않습니다. **문서 근거 없음 (BE-16에서 정함)**: 운영자 수신처 설정(`TELEGRAM_OPERATOR_CHAT_ID`)이 비어 있으면 만들지 않습니다(응답 저장은 성공). 문구와 링크(`{FRONT_URL}/admin/?event=<event_id>`)는 backend/README "운영자 알림 (BE-16)" 절에 둡니다.
- **`dedup_key` 등급 접미사 (V2)**: 주민 알림 키 끝에 알림 등급(`:CAUTION`·`:SUSPECT`)을 붙여 상향 때 같은 이벤트·사용자에 두 행이 생길 수 있게 합니다. V2 이전에 만든 행은 접미사 없이 그대로 두며 새 키와 문자열이 달라 겹치지 않습니다. 중복 방지용이고 키를 해석하는 코드는 없습니다.
- **발송 문구의 등급**: 제목은 `level`로 정합니다(상향 뒤에 늦게 나가는 CAUTION 알림도 '주의 상황 감지'). 행동 줄은 이벤트의 지금 `action`입니다. 5분 재발송 제한 비교에도 같은 `level`을 씁니다.
- **`level` CHECK (V3, BE-15)**: 앱은 enum 이름(대문자)만 넣습니다. collation이 대소문자를 구분하지 않아 소문자는 CHECK로 막지 않습니다.
- MVP는 세대당 대표 계정 1개라 세대 알림은 사용자당 등급별 최대 1행입니다(CAUTION 알림 뒤 상향하면 CAUTION·SUSPECT 2행). 다인 세대가 되면 연결된 사용자마다 만듭니다.

---

## 4. 인덱스와 쿼리 (완료 기준)

`schema-test.sh`가 데이터 3,000건을 넣고 `EXPLAIN`으로 아래 인덱스를 실제로 쓰는지 확인합니다.

| 쿼리 | 사용하는 인덱스 | 화면·작업 |
|---|---|---|
| **세대별 최근 이벤트** | `zone_unit (unit_id, zone_id)` → `event idx_event_zone_started (zone_id, started_at)` | U02·U03, BE-10 |
| **신고 대기 목록** | `fp_report idx_fp_report_status_created (status, created_at)` | A08, BE-8 |
| **내보내기** (판정 완료 기준) | `operator_verdict idx_operator_verdict_created (created_at)` + 각 테이블 `event_id` UK | D-12, BE-10 |
| 5분 재발송 제한 | `event idx_event_zone_started (zone_id, started_at)` → `notification idx_notification_event (event_id)` (등급은 알림 행에서 확인) | BE-4·BE-13 |
| 현재 응답 (세대 기준, 3.10) | `user_response idx_user_response_event (event_id, id)` + `users` PK | U03·U04, BE-10 |
| 알림 발송 작업자 | `notification idx_notification_pending (status, next_attempt_at)` | BE-9 |
| 운영자 이벤트 목록 (기간) | `event idx_event_started (started_at)` | A07, BE-8 |
| [Should] 클립 30일 삭제 대상 | `event idx_event_clip_retention (clip_deleted_at, clip_uploaded_at)` | BE-19 |
| 주민 접근 권한 확인 | `zone_unit` PK `(zone_id, unit_id)` | 모든 주민 API |

홈 현황(U02, BE-14)의 두 조회는 `schema-test.sh`에 없고 이벤트 30,000건에서 `EXPLAIN`으로 따로 확인했습니다. 새 인덱스는 만들지 않습니다.

- 미확인 개수: `zone_unit (unit_id, zone_id)` → `event idx_event_zone_started`로 세대 이벤트만 읽고 응답·신고가 있는 것을 뺌
- 최근 판정 1건: `operator_verdict`를 모두 읽은 뒤 신고·이벤트를 키로 찾음. 판정은 운영자가 한 건씩 남겨 행이 적음

세대별 최근 이벤트:

```sql
SELECT e.*
FROM zone_unit zu
JOIN event e ON e.zone_id = zu.zone_id
WHERE zu.unit_id = :unitId          -- 공용 영역은 매핑이 없어서 자동으로 빠짐 (D-04)
ORDER BY e.started_at DESC
LIMIT 20;
```

신고 대기 목록:

```sql
SELECT r.*, e.started_at, e.zone_id
FROM fp_report r
JOIN event e ON e.id = r.event_id
WHERE r.status = 'PENDING'
ORDER BY r.created_at
LIMIT 50;
```

내보내기 (화면 문서 8.1 출력 항목 기준):

```sql
SELECT e.id AS event_id, e.camera_id, e.zone_id, e.level, e.action,
       e.started_at, e.ended_at, e.confidence, e.model_version,
       -- 동의했고 아직 지워지지 않은 클립만 (실제 파일명은 내보내기 묶음에서 정함)
       IF(r.training_consent AND e.clip_key IS NOT NULL AND e.clip_deleted_at IS NULL,
          e.clip_key, NULL)                         AS clip_file,
       (SELECT ur.response FROM user_response ur
         WHERE ur.event_id = e.id ORDER BY ur.id DESC LIMIT 1) AS user_response,
       r.reason AS report_reason, r.detail AS report_memo,
       COALESCE(r.training_consent, FALSE)          AS training_consent,
       v.verdict AS operator_decision, v.note AS decision_basis, v.created_at AS reviewed_at
FROM operator_verdict v
JOIN event e      ON e.id = v.event_id
LEFT JOIN fp_report r ON r.event_id = e.id
WHERE v.created_at >= :from AND v.created_at < :to
ORDER BY v.created_at;
```

---

## 5. 리뷰에서 정할 것

| # | 항목 | 이 초안의 선택 | 확인 |
|---|---|---|---|
| 1 | 이벤트·알림 테이블 | 3.8 `event`, 3.13 `notification`. 이벤트 수신(BE-4)·텔레그램 발송에서 그대로 쓸 수 있는지 | **확인** (서호진 10/22: 그대로 씀) |
| 2 | 실제 의심 운영자 알림 1회 보장 방식 | 이벤트 컬럼 대신 `notification.dedup_key` 유니크 | **확인** (서호진 10/22) |
| 3 | 카메라 수신 상태 위치 | `camera` 컬럼 (별도 테이블 안 만듦) | **확인** (서호진 10/22) |
| 4 | 텔레그램 연결 코드 | `telegram_link_code` 테이블, chat_id는 `users`에 | **확인** (서호진 10/22, 발송 직전 재확인은 3.13) |
| 5 | 판정 재판정·이력 | 재판정 없음, 행 1개 | **확정** (강원모 10/21, #45 리뷰) |
| 6 | 신고 사유 코드명 | 3.11 표의 4개 | 이창현 (BE-2와 함께) |
| 7 | DB 버전 | MySQL 8.4 LTS. 8.0은 2026-04 커뮤니티 지원 종료, RDS 8.0 표준 지원은 2026-07-31 종료 | **확인** (서호진 10/22, RDS 생성·배정 때 8.4) |
| 8 | 공통 규약 '데이터 모델' 갱신 | 이 문서 머지 후 공통 규약 표를 이 기준으로 갱신 (`user_response` 이력화, 신고 테이블 추가, `notification_log` → `notification`) | 강원모 |

## 6. 범위 밖

- 반복 이벤트 분석 결과 저장(D-15) → BE-11에서 정합니다.
- 시드 데이터 → BE-7. 기본 시드 `db/seed-base`(건물·세대·계정·카메라·감시영역, 배포 포함)와 샘플 시드 `db/seed-sample`(이벤트·응답·신고·판정, local·테스트만). 세대당 대표 계정 1개(4세대 기준), 카메라·감시영역·도어락 위치 포함 (D-03, D-09).
- 실제 스키마 생성 방식 → BE-7에서 Flyway로 정함 (V1 = `V1__schema.sql`).

## 변경 이력

| 버전 | 일자 | 내용 | 작성 |
|---|---|---|---|
| v0.17 | 2026-12-12 | BE-14 U02 홈 현황 반영: 4장에 미확인 개수·최근 판정 조회. 스키마 변경 없음 | 서호진 |
| v0.16 | 2026-12-12 | BE-15 알림 등급 CHECK 반영: 3.13 `level`에 V3 CHECK(`ck_notification_level`, `RESIDENT_INTRUSION`이면 필수, `CAUTION`·`SUSPECT`만, 운영자 알림은 NULL 허용), CHECK 전에 빈 행을 이벤트 등급으로 채움, 소문자는 막지 않음 | 서호진 |
| v0.15 | 2026-12-12 | BE-22 운영자 알림 24시간 기준 변경 반영: 3.13 24시간 정리에서 운영자 알림은 `created_at`부터 셈(주민 알림은 `started_at` 그대로), 운영자용 `last_error` 문구, BE-16 한계 삭제. 스키마 변경 없음 | 서호진 |
| v0.14 | 2026-12-10 | BE-21 영역 수정 시 카메라 잠금 반영: 3.5 수신 상태 컬럼 8개는 엔티티로 쓰지 않음(`insertable`·`updatable = false`), 영역 생성·수정이 camera 행을 `FOR UPDATE`로 읽음. 스키마 변경 없음 | 남주연 |
| v0.13 | 2026-12-10 | BE-18 카메라 heartbeat 수신 반영: 3.5 수신 상태 컬럼을 채우는 규칙(`last_heartbeat_at`은 서버 수신 시각, `last_frame_at` 유지·덮어쓰기, `null_frame_since` 채우기·지우기, `last_fps` 반올림·NULL), 1.2 수신 상태 컬럼만 UPDATE, `camera_health` 테이블로 빼지 않음. 끊김 판단 컬럼은 아직 구현 전. 스키마 변경 없음 | 서호진 |
| v0.12 | 2026-12-09 | BE-19 클립 30일 삭제 반영: 3.8 `clip_deleted_at` 기록 주체·기준 시각(`clip_uploaded_at`)·`clip_key` 유지·모드(기본 off), 4장 삭제 대상 행의 작업 ID. 스키마 변경 없음 | 남주연 |
| v0.11 | 2026-12-07 | BE-16 운영자 실제 의심 응답 알림 반영: 3.13 운영자 알림 생성 규칙(응답 저장과 같은 트랜잭션, 이벤트 행 잠금 뒤 `dedup_key` 먼저 확인, 설정이 비면 안 만듦)·`level` NULL·`chat_id`는 만들 때의 설정값으로 발송·24시간 정리의 한계, 1.2 운영자 알림 이벤트당 1회 행. 스키마 변경 없음(V1의 type·CHECK 그대로) | 서호진 |
| v0.10 | 2026-12-03 | BE-14 U07 주의 알림 설정 반영: 3.3 `caution_alert_enabled`를 바꾸는 API(`PATCH /api/me/settings`)와 알림 대상과의 관계. 스키마 변경 없음 | 서호진 |
| v0.9 | 2026-11-26 | BE-13 등급 상향 반영: 3.13 `level`(V2, CHECK는 V3)·`dedup_key` 등급 접미사·5분 비교는 알림 등급·사용자당 등급별 최대 1행·상향 잠금 순서·발송 문구 등급, 1.2·3.8·4장 같은 내용·level이 NULL인 행은 이벤트 등급으로 5분 비교 | 서호진 |
| v0.8 | 2026-11-10 | BE-10 반영: 1.1 A1·A2와 2장 설계 전제를 영역–세대 N:M 기준으로(응답·확인은 세대 단위, 신고는 이벤트당 1건, #79 리뷰), 3.9 열람 기록 방식(ON DUPLICATE KEY UPDATE, 잠금 조회) | 남주연 |
| v0.7 | 2026-11-08 | BE-12 U03 반영: 3.10 현재 응답은 세대 기준(D-06, 영역 하나에 세대 여러 개 #70)·다른 세대가 먼저 신고한 경우의 한계, 4장 현재 응답 행, 2장 이벤트–응답 관계 | 서호진 |
| v0.6 | 2026-11-06 | BE-9 반영: 3.4 `used_at`(무효화 포함)·`expires_at` 10분, 3.8 `received_at` 용도(D-10 v2.13), 3.13 재시도(일시적 실패는 작업자 전체가 쉼, 횟수로 `FAILED` 안 됨)·24시간 정리(감지 시각 기준, D-10 v2.14)·403 `last_error` "봇 차단: "·발송 작업자 예약·`last_error`·`attempt_count`(`sendMessage` 호출 횟수) | 서호진 |
| v0.5 | 2026-11-03 | BE-4 반영: 3.13 5분 재발송 제한의 경계(정확히 5분이면 발송)·알림 상태 무관, 동시 요청 처리 방식(영역 행 잠금 + READ COMMITTED, PATCH는 이벤트 행 잠금). 1.2 동시 요청 처리 행 추가 | 서호진 |
| v0.4 | 2026-10-31 | BE-7 반영: 스키마는 Flyway V1(`V1__schema.sql`)으로 적용하고 `schema.sql`은 V1 시점 기준 문서(A5, 파일 표), 테스트 DB는 Testcontainers MySQL(A6), 시드 위치(기본·샘플, 6장). 3.13 5분 재발송 제한 기준 확정 표시(결정 문서 v2.9) | 남주연 |
| v0.3 | 2026-10-22 | 서호진 리뷰 반영: 시간대 규칙(1장), 5분 재발송 제한 기준·알림 상태 전이·발송 직전 수신처 확인·dedup 처리(3.13, 1.2), 텔레그램 계정 연결 담당 서호진(3.4), 5장 확인 결과 | 남주연 |
| v0.2 | 2026-10-21 | 재판정 없음 확정 반영 (3.12, 1.1 A3, 5장 #5) | 남주연 |
| v0.1 | 2026-10-20 | 초안: 테이블 13개, 인덱스, DDL·검증 테스트 (MySQL 8.4에서 80개 통과). 설계 가정(1.1)과 앱 검증 규칙(1.2) 명시 | 남주연 |
