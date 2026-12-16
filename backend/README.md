# backend

Spring Boot 4.1 · Java 21 · Gradle · MySQL 8.4 · Flyway

## 실행

### 로컬

```bash
cd backend
docker compose up -d                                   # MySQL 8.4 (localhost:3306, DB villa_guard)
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun         # Windows PowerShell: $env:SPRING_PROFILES_ACTIVE="local"; ./gradlew bootRun
```

- `local` 프로필은 DB 접속 정보·JWT 키·워커 키·클립 재생 URL 서명 키에 개발용 기본값이 있어서 환경 변수 없이 뜹니다. 기본값은 로컬 전용입니다.
- 클립은 `backend/data/clips/<event_id>.mp4`에 저장됩니다(`.gitignore`). 아래 '클립 (BE-9)' 참고
- 앱이 뜰 때 Flyway가 **스키마(V1)·기본 시드(V1.1)·샘플 시드(V1.2)·시연 영역(V1.3)**을 적용합니다. 이미 적용된 버전은 건너뜁니다.
  - DB가 꺼져 있으면 앱이 뜨지 않습니다. 먼저 `docker compose up -d`.
  - DB를 처음 상태로 되돌리려면 `docker compose down -v` → `docker compose up -d` → 앱 다시 기동.
  - 머지 전 시드 파일이 바뀐 버전을 받았다면 체크섬 오류(`Validate failed: Migrations have failed validation`)가 납니다. 위 방법으로 DB를 초기화하세요.
- Swagger UI: http://localhost:8080/swagger-ui.html (`docs/openapi.yaml`을 그대로 띄움, local 프로필에서만)
- 상태 확인: `GET http://localhost:8080/health` → `{"status":"UP"}`

### 시드

| 위치 | 버전 | 내용 | 적용 |
|---|---|---|---|
| `db/seed-base` | V1.1 | 건물·세대·계정·카메라·감시영역 | local·테스트·배포 |
| `db/seed-sample` | V1.2 | 샘플 이벤트 10개·열람·응답·신고·판정, cam-01 가짜 heartbeat | local·테스트만 |
| `db/seed-base` | V1.3 | cam-01 영역을 시연 영상(COM-5 P1)에 맞춤, 공동현관 영역을 cam-02로 옮김 | local·테스트·배포 |

- **시연 영역(V1.3, 1차 통합 준비)**: 워커는 영역·도어락 위치를 `GET /api/cameras/{camera_id}/config`로 받아 씁니다. 그래서 cam-01을 시연 영상 구도에 맞췄습니다(#75 `inference/config/com5-P1.json`과 같은 값).
  - `zone-201-door`(201호): 영역 화면 전체 (0, 0, 1, 1), 도어락 (0.34, 0.38)
  - `zone-common-entrance`(공용): 좌표는 그대로 두고 cam-02로 옮겼습니다. 워커는 발 위치가 여러 영역에 걸치면 작은 영역을 골라서(contracts 3.4), cam-01에 남아 있으면 문 앞 사람이 공용 영역으로 잡힙니다. 지난 샘플 이벤트 10번의 `camera_id`는 cam-01 그대로입니다.
  - 시연 영상이 바뀌면 좌표는 A06 수정 API(`PUT /api/operator/zones/{zone_id}`, 운영자)로 바꾸거나 새 시드 마이그레이션을 추가합니다.

계정 비밀번호는 모두 `villa1234!`입니다(레포에 공개된 값). 배포는 첫 적용 직후 서버에서 비밀번호를 바꾸고 `token_version`을 올립니다(BE-5).

| 아이디 | 역할 | 세대 | 이벤트 (샘플 시드, local) |
|---|---|---|---|
| `operator01` | 운영자 | - | 전체 10개 (공용 영역 포함) |
| `resident201` | 주민 | 201호 | 6개 (`zone-201-door`) |
| `resident202` | 주민 | 202호 | 3개 (`zone-202-door`, `zone-202-back`) |
| `resident101` | 주민 | 101호 | 없음 (빈 목록) |
| `resident102` | 주민 | 102호 | 없음 (빈 목록) |

- 이벤트 id는 `e0000000-0000-4000-8000-0000000000NN` (NN = 01~10). 알림 링크 `/events/{event_id}` 진입 확인에 씁니다.
  내용은 `src/main/resources/db/seed-sample/V1_2__seed_sample.sql`의 이벤트 표를 보세요.
- 시각은 적용한 시점 기준 상대값(10분 전, 1일 전 …)입니다. 날짜를 새로 맞추려면 DB를 초기화하고 다시 기동합니다.
- 클립은 `clip_key`만 있고 실제 파일은 없습니다. 키 형식은 BE-9와 같은 `clips/<event_id>.mp4`라서, 재생을 확인하려면 아무 MP4를 `backend/data/clips/<event_id>.mp4`로 복사하거나 워커 클립 업로드(`POST /api/events/{event_id}/clip`)로 올리면 됩니다. 파일이 없으면 재생 API가 404를 줍니다.

### 테스트

```bash
./gradlew test
```

| 종류 | DB | Docker |
|---|---|---|
| 웹·보안 테스트 (`@WebMvcTest`) | 없음 (저장소는 목) | 필요 없음 |
| DB 테스트 (`MySqlTestSupport` 상속: `com.villaguard.db`, `event`, `notification`, `camera`, `operator`) | Testcontainers MySQL 8.4 | **필요**. 꺼져 있으면 DB 테스트만 skipped로 건너뜀 |

- DB 테스트는 Flyway로 스키마·시드를 적용한 뒤 `ddl-auto=validate`로 엔티티와 테이블이 맞는지, 시드 건수, CHECK 제약, JDBC·JVM 시간대(KST)를 확인합니다.
- DB 테스트는 `main()`과 같은 방식으로 JVM 기본 시간대를 Asia/Seoul로 고정하고 돕니다(`MySqlTestSupport`). 노트북 시간대와 관계없이 배포와 같은 조건입니다.
- 처음 돌릴 때 `mysql:8.4` 이미지를 받느라 시간이 걸립니다(로컬 docker-compose와 같은 이미지).
- 워커 API DB 테스트(`WorkerApiDbTestSupport` 상속)는 MockMvc 요청을 실제 MySQL까지 보내고, 동시 요청·PK 중복 처리를 실제 커밋으로 확인하려고 **트랜잭션으로 감싸지 않습니다.** 대신 테스트 전후로 정리합니다.
  - 테스트 이벤트 id는 `a0000000-0000-4000-8000-`으로 시작하게 만들고(`testEventId(n)`), 이 접두사의 알림 작업·이벤트를 지웁니다.
  - 시드 사용자의 텔레그램 연결·주의 알림 설정은 시드 값(미연결·OFF)으로 되돌립니다. 값이 다른 행만 바꿉니다.
  - DB 테스트는 컨테이너 하나를 같이 씁니다(예: `SeedDataTest`가 이벤트 10개를 확인). 커밋하는 테스트를 새로 만들면 이 규칙을 따릅니다.
- 레포에 CI가 없으므로 **스키마·엔티티를 바꾼 PR은 Docker를 켜고 테스트한 결과를 PR에 적어 주세요.** 결과에 skipped가 있으면 DB 테스트가 돌지 않은 것입니다.

### 배포용 jar

```bash
./gradlew bootJar      # build/libs/villa-guard-0.0.1-SNAPSHOT.jar 하나만 생김 → infra/deploy/app.jar
```

## 스키마 변경 (Flyway)

- 적용되는 파일은 `src/main/resources/db/migration`(스키마)와 `db/seed-base`·`db/seed-sample`(시드)입니다. `docs/schema.sql`은 V1 시점 기준 문서라 고쳐도 DB에 반영되지 않습니다.
- **한 번 적용된 파일은 고치지 않습니다** (주석 포함). 고치면 체크섬이 달라져 앱이 기동하지 않습니다. 배포 DB(RDS)도 같습니다.
- 테이블을 바꿀 때는 `src/main/resources/db/migration/V2__설명.sql`처럼 **다음 번호로 새 파일**을 추가하고 `docs/tables.md`에 반영합니다.
  - 파일 이름: `V<번호>__<설명>.sql` (밑줄 두 개). 번호는 정수로 이어서 씀(V2, V3 …). `V1_1`~`V1_3`은 시드가 쓰고 있음
  - V1.3(시연 영역)은 V2(BE-4 후속)보다 먼저 배포돼야 합니다. V2가 먼저 적용된 DB에 V1.3이 오면 순서가 어긋나 검증이 실패합니다.
  - 같은 번호를 두 사람이 동시에 쓰면 충돌하니 PR 전에 main의 마지막 번호를 확인합니다.
  - V2가 생긴 뒤에 V1.2(샘플)를 배포 DB에 새로 넣으면 순서가 어긋나 검증이 실패합니다. 배포에 샘플을 넣고 싶으면 따로 정합니다.
- **V3(알림 등급 CHECK, BE-15) 뒤에는 BE-13 이전 jar로 되돌리지 않습니다.** 그 jar는 `notification.level`을 넣지 않아 주민 알림 INSERT가 CHECK에 걸리고, 같은 트랜잭션의 이벤트 저장도 실패합니다. BE-13이 들어간 jar로는 되돌릴 수 있습니다. Flyway 기본 설정(`ignore-migration-patterns: *:future`)이라 jar가 모르는 V3가 DB에 있어도 경고만 남기고 기동합니다.
- V3를 배포하기 전에 배포 DB에서 순서대로 확인합니다.

    ```sql
    -- 1. MySQL 버전: 8.0.16 이상이어야 CHECK가 적용됨 (배포는 8.4)
    SELECT VERSION();
    -- 2. 적용된 버전: 마지막이 2이고 success가 모두 1
    SELECT version, success FROM flyway_schema_history ORDER BY installed_rank;
    -- 3. V3가 이벤트 등급으로 채울 행: 있어도 됨
    SELECT COUNT(*) FROM notification WHERE type = 'RESIDENT_INTRUSION' AND level IS NULL;
    -- 4. V3를 실패시키는 행: 0이어야 배포
    SELECT COUNT(*) FROM notification WHERE level IS NOT NULL AND level NOT IN ('CAUTION', 'SUSPECT');
    ```
- V3 뒤에 CHECK 때문에 알림 저장이 막히는 **급한 상황에서만** 배포 DB에서 `ALTER TABLE notification DROP CHECK ck_notification_level;`로 풉니다. 다시 걸 때는 V3 파일의 `UPDATE`(빈 level 채우기) → `ALTER TABLE` 순서로 수동으로 실행합니다.
  - `flyway_schema_history`의 V3 행은 지우지 않습니다. 그대로 둬야 다음 기동 때 V3를 다시 적용하지 않습니다.
- JPA는 테이블을 만들지 않습니다(`ddl-auto: none`). `ddl-auto`로 만들면 CHECK 제약이 빠지기 때문입니다(tables.md 1.1 A5).

## 환경 변수 (배포)

배포에서는 프로필 없이 실행하고 아래 값을 환경 변수(`infra/deploy/.env`)로 넣습니다. **선택**이라고 적은 값 말고는 하나라도 없으면 기동하지 않습니다.

| 이름 | 설명 |
|---|---|
| `DB_URL` | `jdbc:mysql://<호스트>:3306/villa_guard?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8` (시간대 옵션 필수, tables.md 1장) |
| `DB_USER`, `DB_PASSWORD` | DB 계정 |
| `JWT_SECRET` | JWT 서명 키(HS256), 32바이트 이상 임의 문자열 |
| `WORKER_API_KEY` | AI 워커 키(`X-Worker-Key`), 32자 이상 임의 문자열 (contracts 1.1) |
| `CLIP_S3_BUCKET` | 클립 저장 S3 버킷 이름 (BE-9, D-14). 액세스 키는 넣지 않습니다. EC2 인스턴스 프로파일로 접근 |
| `AWS_REGION` | **선택.** S3 리전. 없으면 AWS SDK가 EC2 인스턴스 메타데이터에서 찾습니다 |
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_BOT_USERNAME` | **선택.** 시연용 봇의 토큰과 사용자 이름. 둘 중 하나라도 없으면 텔레그램 꺼짐(앱은 기동, 연결 시작은 503). 아래 "텔레그램 (BE-9)" |
| `FRONT_URL` | **선택.** 주민 웹 주소(알림 링크). 텔레그램을 켜면 필수(없으면 기동 실패) |
| `TELEGRAM_OPERATOR_CHAT_ID` | **선택.** 운영자 알림 수신처. 비우면 운영자 알림을 만들지 않음 |
| `CLIP_RETENTION_MODE` | **선택.** 클립 30일 삭제 작업 모드(BE-19). `off`(기본, 없거나 비어 있어도 off) · `dry-run`(대상만 로그) · `delete`(실제 삭제). S3 삭제는 되돌릴 수 없어서 `dry-run`으로 먼저 확인하고 `delete`로 켬. 다른 값이면 기동하지 않음 |

배포에서도 기동할 때 Flyway가 스키마와 기본 시드를 적용합니다(`spring.flyway.enabled: true`가 기본값). 그래서 DB에 연결되지 않으면 앱이 뜨지 않고, `DB_USER` 계정에는 `villa_guard`의 테이블 생성·변경 권한이 필요합니다(앱 계정 하나로 운영, #61 리뷰).

## 인증·권한 요약 (BE-3)

| 대상 | 인증 |
|---|---|
| `POST /api/auth/login`, `GET /health`, `GET /api/clips/{event_id}` | 없음 (클립은 서명 쿼리, BE-9) |
| 워커 API 6개 (contracts 3장) | `X-Worker-Key`만. JWT로 호출하면 401 |
| `GET /api/me` | 주민·운영자 |
| `/api/me/**`, `POST /api/events/{id}/response`·`/report` | 주민 (운영자는 403) |
| `/api/operator/**` | 운영자 (주민은 403) |
| 그 밖의 `/api/**` | 로그인만 확인. 세대 권한은 각 기능에서 확인 |

- 토큰: 로그인 응답 본문의 `access_token`을 `Authorization: Bearer <토큰>`으로 보냄. 7일, refresh 없음(D-09)
- 요청마다 DB의 `token_version`과 비교해서 다르면 401. 값을 올리면 그 사용자의 기존 토큰이 모두 무효(강제 만료)
- 401·403은 리다이렉트 없이 JSON `{code, message}`로만 응답합니다. 알림 링크로 들어온 미로그인 사용자는 FE가 401을 받아 로그인 화면으로 보내고, 이벤트 id를 유지한 채 로그인 후 원래 이벤트 화면으로 돌려보냅니다. 권한은 그 이벤트를 다시 조회할 때 확인합니다(화면 목록 v0.6).

## 이벤트 수신 (BE-4)

워커 이벤트 API(contracts 3.1·3.2)는 READ COMMITTED 트랜잭션에서 행을 잠그고 처리합니다. 자세한 규칙은 contracts 3·5장, tables.md 3.13에 있습니다.

| 요청 | 먼저 잠그는 행 | 이유 |
|---|---|---|
| `POST /api/events` | 영역(`zone`) 행 `SELECT ... FOR UPDATE` | 같은 영역의 이벤트 생성을 한 줄로 처리해서, 동시에 들어온 이벤트가 서로의 알림 작업을 못 보고 5분 재발송 제한을 통과하지 않게 함 |
| `PATCH /api/events/{event_id}` | 이벤트 행 `SELECT ... FOR UPDATE` (트랜잭션의 첫 조회) | 같은 이벤트의 PATCH가 동시에 와도 서로 다른 `ended_at`이 둘 다 저장되지 않게 함 |

- 이벤트 저장과 주민 알림 작업(`notification`, `PENDING`) 생성은 한 트랜잭션입니다(Transactional Outbox). 실제 텔레그램 발송은 BE-9 발송 작업자가 합니다.
- READ COMMITTED로 두는 이유: MySQL 기본(REPEATABLE READ)이면 트랜잭션의 첫 조회 시점으로 결과가 고정되어, 잠금을 기다린 요청이 앞 요청이 커밋한 알림 작업을 못 볼 수 있습니다.

## 운영자 API (BE-8)

운영자 API는 아래 행을 트랜잭션의 첫 조회로 잠급니다. 격리 수준은 기본(REPEATABLE READ)이고, 감시영역 생성·수정만 READ COMMITTED입니다.

| 요청 | 먼저 잠그는 행 | 이유 |
|---|---|---|
| `POST /api/operator/events/{event_id}/verdict` | 이벤트 행 `SELECT ... FOR UPDATE` | 판정은 이벤트당 1회. 동시에 두 번 저장해도 뒤 요청은 `409 VERDICT_ALREADY_EXISTS`. 그래도 `uk_operator_verdict_event` 위반이 나면 409로 바꿈 |
| `POST /api/operator/events/{event_id}/check` | 이벤트 행 `SELECT ... FOR UPDATE` | 판정·주민 응답(BE-10)과 같은 행·같은 순서 |
| `PUT /api/operator/zones/{zone_id}` (READ COMMITTED) | 영역 행 `SELECT ... FOR UPDATE` → `zone_unit` 교체 → zone·camera UPDATE | BE-4 이벤트 수신과 같이 영역을 먼저 잠금 |
| `POST /api/operator/zones` (READ COMMITTED) | 카메라 행 `SELECT ... FOR UPDATE` → INSERT → camera UPDATE | 같은 카메라에 영역을 동시에 만들 때 FK 공유 잠금끼리 교착이 생기지 않게 함 |

- 판정 저장과 `fp_report.status = REVIEWED`는 한 트랜잭션입니다(tables.md 1.2).
- 감시영역 생성·수정을 READ COMMITTED로 두는 이유: REPEATABLE READ에서는 수정의 `DELETE FROM zone_unit`이 빈 구간 잠금(gap lock)을 남기고 camera 행을 기다리는 사이, 같은 카메라의 생성이 camera 행을 잡은 채 그 구간에 `zone_unit`을 INSERT하려고 해서 교착이 납니다(#70 리뷰, `ZoneConcurrencyDbTest`).
- 감시영역을 저장하면 `camera.config_updated_at`을 올립니다(이전 값보다 최소 1초 뒤). 워커가 5분마다 비교해 영역을 바꿉니다(contracts 3.4). 생성·수정 모두 camera 행을 `FOR UPDATE`로 읽어서, 같은 카메라의 영역을 동시에 고쳐도 다른 트랜잭션이 올린 값을 보고 그보다 1초 뒤로 올립니다(수정은 zone → camera 순서, BE-21). **삭제 API는 없습니다**(`event.zone_id` FK, api-conventions 9장).
- `camera`의 수신 상태 컬럼 8개(`last_heartbeat_at`~`health_changed_at`)는 엔티티에서 `insertable = false, updatable = false`입니다. heartbeat 수신과 끊김 점검의 UPDATE 쿼리만 쓰고, 영역 저장이 카메라 행을 저장해도 이 값은 건드리지 않습니다(BE-21, #107). 새 카메라의 `health_status`는 DB 기본값 `NORMAL`
- **MVP 한계: 운영 중에는 영역의 대상 세대나 위치를 바꾸지 않습니다.** 이벤트의 대상 세대를 따로 저장하지 않고 영역의 현재 매핑(`zone_unit`)으로 판단해서, 기존 영역을 고치면 지난 이벤트도 바뀐 기준으로 보입니다(주민 이벤트 목록·상세 권한, A07 `unit_id` 필터). 반대로 새 영역을 만들면 삭제·사용 중지가 없어 옛 영역이 워커 설정 조회에 남아 계속 감시됩니다. 사용 중지 컬럼(예: `disabled_at`, 설정 조회에서 제외)은 결정 문서에 Could로 남겨 둡니다(#70 리뷰).
- 판정 동시 요청 테스트(`VerdictConcurrencyDbTest`)는 실제로 커밋하고, 끝나면 시드 이벤트 01의 판정을 지웁니다.

## 클립 (BE-9)

워커가 `POST /api/events/{event_id}/clip`(contracts 3.3)으로 올린 MP4를 저장하고, 주민·운영자에게는 만료되는 재생 URL로만 줍니다.

| | 개발 (`local` 프로필) | 배포 (프로필 없음) |
|---|---|---|
| 저장소 (`app.clip.storage`) | 로컬 폴더 `app.clip.local.dir`(기본 `./data`) | S3 `CLIP_S3_BUCKET` (퍼블릭 차단, EC2 인스턴스 프로파일) |
| 키 (`event.clip_key`) | `clips/<event_id>.mp4` | 같음 |
| 재생 URL (`clip_url`) | `http://localhost:8080/api/clips/{event_id}?expires=&signature=` (HMAC-SHA256 서명, `CLIP_URL_SECRET`) | S3 서명 URL |
| 재생 | `GET /api/clips/{event_id}`가 서명·만료 확인 후 파일 전송, Range 요청은 206 | 브라우저가 S3에서 직접 받음 (이 API는 404) |

- **크기**: multipart 파일 50MB·요청 55MB, 메모리에 올리지 않고 임시 파일로 받음(`file-size-threshold: 0B`). 50MB 초과는 `413 PAYLOAD_TOO_LARGE`. Nginx 상한은 60MB이고 Tomcat `max-swallow-size`도 60MB로 맞춰 413 응답 전에 연결이 끊기지 않게 함(architecture 143줄)
- **입력 확인**: 빈 파일, MP4가 아닌 파일(앞부분 `ftyp` 상자만 확인), `clip_ended_at`이 `clip_started_at`보다 앞섬 → `400 INVALID_REQUEST` + `errors`. 코덱·해상도·fps는 워커 책임이라 보지 않음
- **저장 순서**: 이벤트 확인(없으면 404, 파일 저장 안 함) → 파일 저장(트랜잭션 밖) → 짧은 트랜잭션에서 이벤트 행 `SELECT ... FOR UPDATE` 후 클립 칸 갱신. 이벤트 상태(OPEN·ENDED)와 관계없이 받고, 다시 올리면 같은 키에 덮어씀
- **재생 URL 발급**: 이벤트 상세 API(BE-10)가 `ClipUrlIssuer.issue(event)`로 받음. `READY`일 때만 값이 있고 유효시간은 10분(`app.clip.url-ttl`). 만료되면 FE가 상세를 다시 불러 새 URL을 받음
- **30일 삭제 ([Should], D-11, BE-19)**: 아래 "클립 30일 삭제" 참고

### 클립 30일 삭제 (BE-19)

`ClipRetentionJob`이 1시간마다(기동 5분 뒤 처음) 모드(`app.clip.retention.mode`, 환경 변수 `CLIP_RETENTION_MODE`)에 따라 돕니다. S3에서 지운 클립은 되돌릴 수 없어서 **기본은 `off`** 입니다(12/8 원모님 요청).

| 모드 | 하는 일 |
|---|---|
| `off` (기본) | 아무것도 안 함. 값이 없거나 비어 있어도 `off` |
| `dry-run` | `previewExpired()`: 삭제 대상 건수, 기준 시각, 그중 판정 대기(`PENDING`) 오탐 신고가 걸린 건수, 오래된 순 앞 10건의 이벤트 id를 로그로 남김(0건이어도). 행 잠금·파일 삭제·`clip_deleted_at` 기록 없음 |
| `delete` | `deleteExpired()`: 아래 순서로 실제 삭제 |

켜는 순서: 서버 `.env`에 `CLIP_RETENTION_MODE=dry-run` → 재기동 → 하루 정도 로그 `[확인 모드] 클립 보관 만료 대상 N건 (…, 판정 대기 신고 M건) …`로 대상 확인(기동 5분 뒤 첫 실행, 이후 1시간마다). 판정 대기 신고가 있으면 A08에서 먼저 판정 → 문제없으면 `delete`로 바꾸고 재기동. 기동 로그 `클립 보관 만료 정리 모드: …`로 지금 모드를 볼 수 있음. 모르는 값(오타)이면 기동하지 않음.

실제 삭제(`delete`)는 이렇게 합니다.

- **대상**: `clip_uploaded_at`이 지금 − 보관 기간(`app.clip.retention.period`, 기본 `30d`) 이전이고 `clip_deleted_at`이 NULL인 클립. 오래된 순으로 한 번에 최대 100개(`batch-size`), 남은 것은 다음 실행. 인덱스 `idx_event_clip_retention`
- **한 건씩 짧은 트랜잭션**: 이벤트 행 `SELECT ... FOR UPDATE` → 조건 다시 확인(그사이 다시 올라왔으면 건너뜀) → 저장소 파일 삭제 → `clip_deleted_at = 지금`. 행과 `clip_key`는 남기고 상태는 `EXPIRED`(재생 URL 없음, 내보내기 제외)
- **파일 먼저, 기록 나중**: 기록이 실패해도 다음 실행에서 다시 대상이 되고 없는 파일 삭제는 오류가 아님. 반대 순서면 파일 삭제가 실패했을 때 파일이 남은 채 다시는 대상이 되지 않음
- **실패**: 저장소 오류는 그 건만 롤백, 로그에는 이벤트 id와 요약만(업로드와 같은 규칙), 다음 실행에서 다시 시도
- **S3 시간 제한**: 행을 잠근 채 S3를 부르므로 삭제 요청에만 10초 제한(`S3ClipStorage.DELETE_TIMEOUT`, `apiCallTimeout`)을 둠. S3가 느려도 잠금·DB 연결을 10초 넘게 쥐지 않고 실패로 넘어감. 업로드는 50MB라 제한을 걸지 않음
- **다시 올리면**: 업로드가 `clip_uploaded_at`을 새로 쓰고 `clip_deleted_at`을 지워서 `READY`로 돌아오고 30일을 새로 셈
- **테스트**: `application-test.yml`은 `mode: "off"`이고, 테스트는 서비스를 직접 부름
- **로컬**: 기본 `off`라 로컬 샘플 데이터는 그대로. `delete`로 켜면 샘플 시드를 적용한 지 30일이 지난 로컬 DB에서는 샘플 이벤트의 `READY` 클립이 `EXPIRED`로 바뀜(샘플 클립은 원래 파일이 없음)
- **한계 (판정 전 만료)**: 오탐 신고가 30일 안에 판정되지 않으면 클립이 지워져 운영자도 볼 수 없음. D-11(최대 30일)대로라 막지 않고, 확인 모드 로그의 판정 대기 신고 건수로 미리 알 수 있게 함
- **한계 (재업로드와 겹침)**: 업로드는 파일을 트랜잭션 밖에서 먼저 저장하므로, 30일 지난 이벤트에 클립이 다시 올라오는 순간과 삭제가 겹치면 새 파일이 지워지고 상태는 `READY`로 남을 수 있음. 워커가 30일 지난 클립을 다시 보내는 경우는 없어서 막지 않음

## 패키지

```
com.villaguard
├─ auth          로그인 API
├─ user          건물·세대·사용자 엔티티, /api/me
├─ camera        카메라·감시영역·영역-세대 매핑 엔티티, 저장소(카메라 확인, 영역 행 잠금), 워커 카메라 설정 API
│  └─ heartbeat  워커 수신 상태 보고 API(POST /api/cameras/{camera_id}/heartbeat), 수신 상태 컬럼 UPDATE (BE-18)
├─ event         이벤트·열람·응답·신고·판정 엔티티, 워커 이벤트 API(POST·PATCH /api/events)와 수신 서비스
├─ notification  알림 작업(Outbox) 엔티티, 주민 알림 대상·5분 재발송 제한 판단, 실제 의심 응답 운영자 알림 생성, 발송 작업자
├─ operator      운영자 API: 신고 목록(A08), 판정, 감시영역(A06), 카메라·세대 조회, 이벤트 조회·확인(A07)
├─ clip          클립 저장소(로컬·S3), 워커 클립 업로드 API, 재생 URL 발급, 로컬 재생 API(BE-9), 30일 삭제 주기 작업(BE-19)
├─ telegram      텔레그램 연결 코드 엔티티
├─ settings      주민 주의 알림 설정 API(U07 /api/me/settings)
├─ security      보안 체인, JWT 발급·검증, token_version 확인, 워커 키 필터, 401·403 응답
├─ config        설정값(app.jwt, app.worker)
└─ common        공통 오류 응답, /health, 시각 규칙(time.KstTime), JPA 공통(jpa.AssignedIdEntity)
```

## 엔티티 규칙 (BE-7)

엔티티는 `V1__schema.sql` 13개 테이블을 그대로 매핑합니다. 상태를 바꾸는 메서드와 저장소(Repository)는 각 기능 작업에서 추가합니다.

- DB 기본값 컬럼(`created_at` 등)은 `@Generated`로 두어 INSERT에서 빠지고 DB가 세션 시간대(KST)로 채웁니다. `next_attempt_at`·`config_updated_at`·`last_viewed_at`처럼 나중에 앱이 바꾸는 컬럼도 UPDATE로는 앱 값이 저장됩니다(`EntityMappingTest`로 확인).
- `CHAR(36)`(이벤트 id)·`CHAR(60)`(비밀번호 해시)은 `columnDefinition`을 적어야 스키마 검증을 통과합니다. 이벤트 id를 참조하는 FK에도 붙입니다.
- **id를 직접 넣는 엔티티**(`Event`·`TelegramLinkCode`·`Camera`·`Zone`·`ZoneUnit`·`EventView`)는 `AssignedIdEntity`를 상속합니다. `new`로 만든 객체를 `save()`하면 항상 INSERT이고, 같은 id가 이미 있으면 덮어쓰지 않고 PK 중복 예외(`DataIntegrityViolationException`)가 납니다. 이벤트 재전송 멱등 처리(contracts 1.4)는 그 예외나 사전 조회로 처리합니다.

## 시각 규칙 (BE-7)

contracts 1.2·api-conventions 4장: API 시각은 ISO 8601 한국 시간 초 단위(`2026-11-02T22:14:05+09:00`)입니다.

| 위치 | 타입 | 규칙 |
|---|---|---|
| DB·엔티티 | `LocalDateTime` | 한국 시간 그대로, 초 단위 |
| 응답·요청 DTO | `OffsetDateTime` | 응답은 `KstTime.toApi(엔티티 시각)`, 요청은 `KstTime.fromApi(받은 시각)`으로 바꿈 |
| 현재 시각 | `KstTime.now()` | 한국 시간, 초 단위 |

- DTO에 `LocalDateTime`을 그대로 두면 `+09:00` 없이 나가므로 쓰지 않습니다.
- `OffsetDateTime`은 오프셋을 그대로 유지해 나갑니다(Jackson 3.1). `spring.jackson.time-zone`을 설정하면 바뀌니 설정하지 않습니다. `ApiTimeJsonTest`가 실제 JSON 형식을 고정해 둡니다.
- 요청에 `Z` 등 다른 오프셋이 와도 `fromApi`가 같은 순간의 한국 시간으로 바꿉니다.
- JVM 기본 시간대는 `main()`에서 Asia/Seoul로 고정합니다(`KstTime.useAsJvmDefault()`). 배포 이미지 기본값(UTC)과 관계없이 `LocalDateTime.now()`가 KST가 됩니다.

## 텔레그램 (BE-9)

### 환경 변수

아래 값은 **없어도 앱이 기동합니다**. 토큰이나 봇 이름 중 하나라도 없으면 텔레그램 꺼짐으로 보고 polling·발송 작업자를 만들지 않으며, `POST /api/me/telegram`은 `503 SERVICE_UNAVAILABLE`입니다(상태 조회·해제는 그대로 동작). 다른 팀원 로컬과 테스트는 꺼진 상태로 돕니다.

| 이름 | 설명 |
|---|---|
| `TELEGRAM_BOT_TOKEN` | Bot API 토큰(BotFather 발급) |
| `TELEGRAM_BOT_USERNAME` | 봇 사용자 이름(`@` 없이). 딥링크 `https://t.me/{봇 이름}?start={연결 코드}` |
| `FRONT_URL` | 주민 웹 주소. 알림 링크 `{FRONT_URL}/events/{event_id}`(contracts 5장). 텔레그램을 켜면 필수(없으면 기동 실패). local 프로필 기본값은 `http://localhost:5173` |
| `TELEGRAM_OPERATOR_CHAT_ID` | 운영자 알림 수신처(D-10, 화면 없이 설정값). 비우면 운영자 알림을 만들지 않음 |

### 토큰 운영 규칙

- 토큰은 환경 변수(`.env`)로만 넣고 레포·로그·이슈에 남기지 않습니다. 앱은 토큰과 운영자 `chat_id`를 로그에 쓰지 않습니다.
- **개발용 봇과 시연용 봇은 토큰이 다릅니다.** 개발용 토큰은 각자 로컬에만, 시연용 토큰은 EC2 `.env`에만 둡니다. 같은 토큰으로 두 곳에서 polling하면 텔레그램이 한쪽에 409를 주고 `/start` 메시지가 어느 쪽으로 갈지 정해지지 않습니다.
- `org.springframework.web.client` 로그를 DEBUG로 켜면 Bot API 요청 주소(`/bot<토큰>/...`)에 든 토큰이 그대로 찍힙니다. **배포·시연에서는 켜지 않습니다.**
- 토큰이 틀리면(Bot API 401·404) 특정 알림의 실패로 보지 않고 발송·polling을 잠깐 쉽니다. 쌓인 알림은 토큰을 고치면 늦게라도 나갑니다(D-10 v2.13).

### 시계

알림의 "N분 전" 표시는 발송 시각(서버 시계)과 감지 시각(`started_at`, 워커 PC 시계)의 차이로 계산합니다(D-10 v2.13). **워커 PC와 서버는 시계를 자동 동기화(NTP)해야 합니다.** 감지 시각이 발송 시각보다 미래로 오면 "N분 전"은 빼고 감지 시각만 씁니다.

### 계정 연결 (U07)

| 요청 | 먼저 잠그는 행 | 이유 |
|---|---|---|
| `POST /api/me/telegram` (READ COMMITTED) | 사용자 행 `SELECT ... FOR UPDATE` → 이전 미사용 코드 무효(`used_at`) → 새 코드 INSERT | 같은 사용자가 동시에 눌러도 미사용 코드가 1개만 남게 함 |
| `DELETE /api/me/telegram` (READ COMMITTED) | 사용자 행 `SELECT ... FOR UPDATE` → `chat_id` 해제, 미사용 코드 무효 | 연결 대기 중이면 연결 취소 |
| 봇 `/start {코드}` (READ COMMITTED) | 코드의 사용자 id만 잠금 없이 읽음 → 사용자 행 `SELECT ... FOR UPDATE` → 코드 확인 → `chat_id` 저장, 코드 `used_at` | 연결 시작·해제와 같은 순서라 교착이 없고, 같은 코드를 두 채팅이 동시에 눌러도 하나만 연결 |

- 연결 코드는 32자(base64url), 10분 유효, 한 번만 사용합니다(api-conventions 9장).
- `/start` 결과별 봇 안내: 연결됨, 이미 연결됨(같은 메시지를 다시 받은 경우 포함), 만료(없는 코드·만료·이미 씀·무효, 흐름 C 5번 문구), 이 텔레그램이 다른 계정에 연결됨(코드는 그대로 둠). 코드 없는 `/start`에는 웹에서 연결하라고 안내하고, 그룹 메시지나 다른 글에는 답하지 않습니다.

### long polling

- `TelegramPoller`가 전용 스레드 하나에서 `getUpdates`(대기 25초)를 반복합니다. 텔레그램이 꺼져 있으면 만들지 않습니다.
- offset은 DB에 저장하지 않고 메모리에만 둡니다. 재시작하면 마지막 묶음이 한 번 더 올 수 있지만 `/start`를 다시 처리해도 결과가 같아서(이미 연결됨) 괜찮습니다. 이때 주민은 "이미 연결돼 있어요" 안내를 한 번 더 받을 수 있습니다.
- 한 메시지 처리에서 오류가 나면 건너뛰고 다음으로 넘어갑니다(주민은 Start를 다시 누르면 됨).
- 쉬는 시간: 401·404(토큰 오류)와 400류 최종 실패(요청 자체가 잘못돼 바로 다시 불러도 같음) 1분, 409(같은 토큰으로 다른 곳에서 polling 중) 경고 후 30초, 네트워크·5xx 5초, 429는 `retry_after`. 같은 문제는 처음 한 번만 로그를 남기고 풀리면 한 번 알립니다.
- 테스트는 `app.telegram.polling-enabled: false`(application-test.yml)로 polling을 끕니다.

### 발송 작업자

- `NotificationDispatcher`가 1초마다 `PENDING`이고 보낼 시각이 된 알림을 최대 20개 가져와 보냅니다. 주민 알림(`RESIDENT_INTRUSION`)과 운영자 실제 의심 응답 알림(`OPERATOR_SUSPICIOUS`, BE-16, 아래 "운영자 알림" 절)이고, 카메라 중단·복구 알림은 아직 가져가지 않습니다. 오래된 `PENDING`도 보냅니다(D-10 v2.13). 24시간이 넘은 것만 보내지 않고 `FAILED`로 정리합니다(D-10). 주민 알림은 이벤트 감지 시각(`started_at`), 운영자 알림은 알림을 만든 시각(`created_at`)부터 셉니다. 텔레그램이 꺼져 있으면 만들지 않고, 테스트는 `app.telegram.dispatcher-enabled: false`로 끕니다.

| 단계 | 트랜잭션 (READ COMMITTED) | 내용 |
|---|---|---|
| 가져오기 | `SELECT ... FOR UPDATE SKIP LOCKED LIMIT 20` → `next_attempt_at` = 지금 + 2분(예약) → 커밋 | 다른 작업자가 잠근 행은 건너뜀. 예약한 행은 2분 동안 다시 안 잡힘 |
| 발송 직전 확인 | 행마다. 주민 알림이면 이벤트 `started_at`과 `users.telegram_chat_id`, 운영자 알림이면 행의 `created_at`을 다시 읽음 | 주민 알림은 감지 후 24시간이 넘었으면 `FAILED`("감지 후 24시간 안에 보내지 못함"), 운영자 알림은 만든 뒤 24시간이 넘었으면 `FAILED`("응답 알림을 만든 뒤 24시간 안에 보내지 못함"). 주민 알림은 해제(NULL)면 `FAILED`("텔레그램 연결 해제됨"), 바뀌었으면 행의 `chat_id`를 현재 값으로. 운영자 알림은 행의 `chat_id`(만들 때의 설정값)로 보냄. `FAILED`는 보내지 않았으므로 `attempt_count`는 그대로 |
| 보내기 | 트랜잭션 밖 | 문구는 보내기 직전 시각으로 만듦. 50ms 간격, 같은 채팅은 1초 간격 |
| 결과 기록 | 행마다. `PENDING`이고 `next_attempt_at` = 예약 시각인 행만 | 예약이 풀려 다른 작업자가 다시 잡은 행이면 0행이라 덮어쓰지 않음 |

- 예약 시각은 초 단위로 잘라 씁니다. `next_attempt_at`은 `DATETIME`(초)이라 소수점이 있으면 MySQL이 반올림해서, 결과 기록 조건이 같은 시각인데도 맞지 않습니다.
- 실패 처리(tables.md 3.13):
    - 일시적 실패(네트워크·5xx, 발송 중 409)는 텔레그램 쪽 장애로 보고 알림을 `PENDING`으로 둔 채 작업자 전체가 쉽니다. 연속 장애 횟수에 따라 30초 → 1분 → 2분 → 5분, 그 뒤는 5분 유지이고, 한 건이라도 성공하면 처음으로 돌아갑니다. 횟수로 `FAILED`가 되지 않아서 장애가 풀리면 쌓인 알림이 나갑니다.
    - 429는 `retry_after`, 봇 토큰 오류(401·404)는 1분 동안 작업자 전체가 쉽니다.
    - 쉬게 만든 행은 쉬는 시각 + 1초로, 묶음의 남은 행은 쉬는 시각으로 미뤄서 실패한 행이 다음 묶음의 맨 뒤로 갑니다(그 행만의 문제여도 다른 알림을 막지 않게).
    - 최종 실패(400·403 봇 차단)는 그 알림만 `FAILED`이고 작업자는 계속 보냅니다. 403이어도 연결을 자동으로 해제하지 않고, `last_error` 앞에 "봇 차단: "을 붙여 운영자가 알림이 안 가는 세대를 찾을 수 있게 합니다.
    - `attempt_count`는 `sendMessage`를 부른 횟수(결과와 관계없이, 진단용)입니다.
    - 같은 쉬는 이유는 로그를 한 번만 남기고, 풀리면 "다시 정상"을 한 번 남깁니다.
- 예약 만료 30초 전이 지나면 남은 행은 보내지 않고 둡니다. 예상 못 한 오류가 난 행도 기록하지 않고 넘어가서, 예약이 풀리면 다시 잡힙니다.
- 시각은 주입한 `Clock`(`common/time/ClockConfig`, Asia/Seoul)으로 읽어 테스트에서 고정합니다. JVM 기본 시간대가 UTC인 배포 이미지에서도 한국 시간으로 계산됩니다(`NotificationTimeZoneTest`).

한계:

- 텔레그램이 메시지를 받은 뒤 결과를 기록하기 전에 서버가 죽거나 응답 시간이 초과되면, 예약이 풀린 뒤 **같은 알림이 한 번 더 갈 수 있습니다**(architecture.md 7장 "별도로 고려").
- `sendMessage`는 요청 시간 제한 10초를 씁니다(polling `getUpdates`는 35초, 아래 "연결 끊김 복구와 로그" 절). 텔레그램이 메시지를 이미 받았는데 응답이 늦어 시간 초과가 나면 일시적 실패로 보고 다시 보내므로, **재시도 때 같은 알림이 한 번 더 갈 수 있습니다**.
- 발송 직전 확인과 실제 발송 사이에 주민이 연결을 해제하면, 그 알림 한 건은 **이전 chat으로 갈 수 있습니다**.
- CAUTION 알림을 받을지(`caution_alert_enabled`)는 **알림 작업을 만든 시점(이벤트 수신 때)** 기준입니다. 그 뒤에 설정을 끄더라도 이미 만든 알림은 보냅니다.
- 감지 시각부터 24시간이 넘도록 못 보낸 주민 알림은 보내지 않습니다(장애가 그만큼 길었거나 워커 장애로 이벤트가 늦게 도착한 경우, D-10). 운영자 알림은 만든 시각부터 24시간입니다(BE-22). 24시간은 `NotificationSendService.STALE_AFTER` 상수입니다. 못 보낸 알림 건수 안내는 범위에서 빼고 보고서에 한계로 남깁니다 (D-10).
- 알림 제목은 알림 행을 만든 시점의 등급(`notification.level`, V2)으로 정합니다. 그래서 상향 전에 만든 CAUTION 알림이 상향 뒤에 나가도 '주의 상황 감지'입니다. 주민 알림은 `notification.level`이 항상 있습니다(V3 CHECK). 5분 재발송 제한도 이 등급으로 비교합니다. 행동 줄은 이벤트의 지금 `action`이라 상향 뒤에 나가는 CAUTION 알림에는 바뀐 행동이 보입니다.

### 연결 끊김 복구와 로그 (BE-20)

**HTTP/1.1 고정과 이유**

- Bot API용 `HttpClient`는 HTTP/1.1로 고정합니다(`TelegramConfig.httpClient()`). JDK 기본값은 HTTP/2입니다.
- HTTP/2는 같은 호스트로 가는 요청을 TCP 연결 하나에 겹쳐 보내고, 시간 초과로 요청을 취소해도 그 스트림만 끊고 연결은 풀에 남깁니다. 연결이 응답 없이 끊기면(패킷만 사라지고 오류가 오지 않는 경우) 다음 요청도 같은 연결로 들어가 매번 시간 초과가 나고, 앱을 재시작하기 전까지 복구되지 않았습니다. polling이 쉬지 않고 요청을 보내서 연결이 놀고 있다고 판단돼 닫히는 일도 없었습니다.
- HTTP/1.1은 시간 초과로 취소하면 그 연결을 닫으므로 다음 요청은 새 연결을 열어 바로 복구됩니다(`TelegramClientReconnectTest`).

**발송·polling 분리와 시간 제한**

| | 연결 풀 | 요청 시간 제한 | 비고 |
|---|---|---|---|
| 발송(`sendMessage`) | 발송 전용 `HttpClient` | 10초(`TelegramConfig.SEND_TIMEOUT`) | |
| polling(`getUpdates`) | polling 전용 `HttpClient` | 35초(`TelegramConfig.POLL_READ_TIMEOUT`) | long polling 대기 25초보다 길게 |

- 두 `HttpClient`는 연결 풀을 같이 쓰지 않아서, polling 연결이 막혀도 발송은 다른 연결로 나갑니다. 연결 시간 제한은 둘 다 5초입니다.
- 발송이 35초가 아니라 10초에 시간 초과로 끝나므로 장애 때 발송 작업자 스레드를 붙잡는 시간도 줄어듭니다. 시간 초과 뒤 재시도하면 같은 알림이 한 번 더 갈 수 있는 점은 같습니다.

**로그** (토큰·`chat_id`·연결 코드는 남기지 않음)

| 로그 | 레벨 | 언제 |
|---|---|---|
| `텔레그램 HTTP 클라이언트 (HTTP/1.1, 연결 5초, 발송 10초, polling 35초)` | INFO | 앱 시작(텔레그램 켜짐) |
| `알림 발송 완료 id=… type=… attempt=…` | INFO | 발송 성공마다. `attempt`는 이번 시도를 포함한 `sendMessage` 호출 횟수 |
| `텔레그램 발송 쉼 (…초부터, 이유): 실패 내용` | WARN | 작업자가 쉬기 시작할 때(같은 이유는 처음 한 번) |
| `알림 발송 다시 미룸 id=… attempt=… 종류(상태), …초 쉼, 다음 시도 … (연속 장애 n번째)` | WARN | 장애·429·토큰 오류로 미룰 때마다. 상태가 없으면 `네트워크`, 연속 장애 횟수는 장애일 때만 |
| `텔레그램 발송이 다시 정상입니다 (장애 …, 실패 n번)` | INFO | 쉬던 작업자가 다시 성공했을 때. 장애 시간은 첫 실패부터 |
| `텔레그램 polling 실패, …초 뒤 다시 시도: 실패 내용` | INFO | polling 실패 시작(같은 문제는 처음 한 번) |
| `텔레그램 polling 실패 계속 (n번, …째): 실패 내용` | WARN | 같은 실패가 이어지면 5분마다 |
| `텔레그램 polling이 다시 정상입니다 (장애 …, 실패 n번)` | INFO | polling이 다시 성공했을 때 |

**장애 때 볼 로그** (서버 `~/villa-guard`에서. app 로그 시각은 한국 시간, nginx 로그는 UTC)

```bash
# 지금 jar가 HTTP/1.1 설정으로 떠 있는지
docker compose logs app | grep "텔레그램 HTTP 클라이언트"

# 최근 1시간 텔레그램 발송·polling 흐름 한눈에
docker compose logs --since 1h app | grep -E "알림 발송|텔레그램 (발송|polling)"

# 발송: 성공·미룸·최종 실패와 복구
docker compose logs --since 1h app | grep -E "알림 발송 (완료|다시 미룸|실패)|텔레그램 발송"

# polling: 실패가 이어지는지, 복구됐는지
docker compose logs --since 1h app | grep "텔레그램 polling"

# 실시간으로 지켜보기
docker compose logs -f --since 1m app | grep --line-buffered -E "알림 발송|텔레그램"
```

- 판단 요령: `알림 발송 다시 미룸`이 이어지는데 `다시 정상`이 없으면 아직 장애입니다. polling은 실패가 이어지면 5분마다 `polling 실패 계속`이 남으므로, 그 로그가 멈추고 `polling이 다시 정상` 로그가 남았는지 봅니다.
- 호스트에서 `curl https://api.telegram.org`가 정상인데 앱만 계속 시간 초과면 앱 쪽 연결 문제입니다. 이 변경 뒤에는 다음 시도에서 새 연결로 복구되어야 합니다. 그래도 안 풀리면 `docker compose restart app` 전에 위 로그를 저장해 둡니다.

## 주의 알림 설정 (U07, BE-14)

`GET`·`PATCH /api/me/settings`로 주민이 주의(CAUTION) 알림 수신 여부(`users.caution_alert_enabled`, 기본 꺼짐, D-10)를 보고 바꿉니다. 코드는 `settings` 패키지, 명세는 openapi `getMySettings`·`updateMySettings`입니다.

| 요청 | 먼저 잠그는 행 | 이유 |
|---|---|---|
| `GET /api/me/settings` | 없음 (읽기 전용) | |
| `PATCH /api/me/settings` (READ COMMITTED) | 사용자 행 `SELECT ... FOR UPDATE` → 값 변경 | Hibernate는 바뀐 엔티티의 모든 컬럼을 UPDATE하므로, 잠그지 않으면 그사이 커밋된 텔레그램 연결·해제(`chat_id`)를 읽은 때의 값으로 덮어쓸 수 있음. 텔레그램 연결 처리와 같은 방식 |

- 바꾼 값은 다음에 들어오는 CAUTION 이벤트의 알림 대상 결정(`NotificationRepository.findResidentRecipients`)부터 쓰입니다. SUSPECT 이벤트와 등급 상향 알림은 이 값과 관계없이 보내고, 텔레그램이 연결되지 않았으면 켜도 알림이 가지 않습니다.
- 요청은 신고 API의 `training_consent`처럼 `Boolean` + `@NotNull`로 받습니다. 필드가 없거나 `null`이면 `400` + `errors[caution_alert_enabled]`, boolean으로 읽을 수 없는 값(`"yes"` 등)은 JSON 변환 단계에서 `errors` 없는 `400`입니다. Jackson 기본 설정이라 `"true"`·`1` 같은 값은 boolean으로 바뀌어 통과합니다.
- 세대는 확인하지 않습니다. 사용자 단위 값이고, 주민은 DB CHECK(`ck_users_role_unit`)로 세대가 항상 있습니다. 역할(RESIDENT)은 `SecurityConfig`가 `/api/me/**`에서 확인합니다.
- 테스트: `AlertSettingsControllerTest`(응답 형식·검증·권한), `AlertSettingsApiDbTest`(저장, 텔레그램 연결 유지, 동시 연결과의 잠금, 켜고 끈 뒤 CAUTION 이벤트의 알림 작업)

## 주민 홈 현황 (U02, BE-14)

`GET /api/me/home` 하나로 주민 웹 홈에 필요한 값을 모두 줍니다. 코드는 `resident` 패키지의 `MyHome*`, 명세는 openapi `getMyHome`입니다.

| 값 | 가져오는 곳 |
|---|---|
| `unit` | `GET /api/me`와 같은 조회(`UserRepository.findWithUnitById`) |
| `unconfirmed_count` | `MyHomeRepository.countUnconfirmed`: 우리 세대 응답도 오탐 신고도 없는 이벤트 |
| `recent_events` | `MyEventService.list`(U03)의 앞 2개 |
| `latest_review` | `MyHomeRepository.findLatestReviews`: 신고가 있는 이벤트 중 판정 시각이 가장 늦은 것 |
| `telegram` | `TelegramLinkService.status` |
| `unanswered_events` | `unconfirmed_count`가 0이 아니면 `MyEventService.list(unanswered=true)`(U03)의 앞 3개, 0이면 빈 목록. 조건은 `EventRepository.UNANSWERED`라 `unconfirmed_count`와 같음 |

- 읽기 전용 트랜잭션 하나이고 열람 기록(`event_view`)은 남기지 않습니다. 조회는 최대 16번(로그인 확인 조회 제외)이며 이벤트 수가 늘어도 같습니다.
- 다른 세대가 먼저 신고한 이벤트는 우리 세대가 응답할 수 없어 미확인에서 뺍니다. 그래서 U03 목록의 `confirmed: false` 수와 다를 수 있습니다.
- 카메라 수신 상태는 넣지 않습니다. 끊김 판단(`health_status`)이 구현되지 않아 늘 정상으로 보이기 때문입니다.
- 배포할 때는 이 API가 들어간 jar를 홈 화면이 있는 주민 웹보다 먼저 올립니다. jar를 이전 것으로 되돌리면 주민 웹도 같이 되돌립니다.
- 테스트: `MyHomeControllerTest`(응답 형식·권한), `MyHomeServiceDbTest`(값 계산, 열람 기록을 남기지 않는지)

## 운영자 알림 (BE-16)

주민이 U04에서 '실제 의심 상황이에요'(`SUSPICIOUS`)로 응답하면 운영자 텔레그램으로 알립니다. 같은 이벤트에서는 한 번만 보냅니다(D-06, D-10, architecture.md 흐름 B 4번). 코드는 `notification/OperatorAlertService`이고, 응답 저장(`EventResponseService.respond`)이 응답을 저장한 뒤 부릅니다. API 명세는 바뀌지 않습니다(api-conventions 8.1, 서버 내부 작업).

| 단계 | 내용 |
|---|---|
| 만들기 | 응답 저장과 같은 트랜잭션에서 `notification` 행(`OPERATOR_SUSPICIOUS`, PENDING)을 만듦. `recipient_user_id`·`level`은 NULL, `dedup_key`는 `OPERATOR_SUSPICIOUS:<event_id>` (tables.md 3.13) |
| 보내기 | 주민 알림과 같은 발송 작업자(위 "발송 작업자" 절). 재시도·장애 시 쉬기·같은 채팅 1초 간격이 같음. 24시간 정리는 만든 시각부터 셈(아래) |

- **언제 만드나**: 저장한 응답이 `SUSPICIOUS`일 때만입니다. 처음이든 '잘 모르겠어요'에서 바꿨든 같습니다. 같은 이벤트에 운영자 알림 행이 이미 있으면 만들지 않으므로, `SUSPICIOUS` → `UNSURE` → `SUSPICIOUS`, 같은 세대 다른 사용자, 다른 세대의 응답도 모두 1회입니다. 오탐 신고(NORMAL)와 신고 뒤 응답(409)은 만들지 않습니다.
- **동시 응답**: 응답 저장은 이벤트 행을 먼저 잠급니다(`SELECT ... FOR UPDATE`). 잠금을 기다린 요청은 앞 요청이 커밋한 알림 행을 보고 만들지 않습니다. 그래서 유니크 위반을 잡지 않고 행이 있는지 먼저 확인합니다. 키가 겹쳐 응답 저장이 롤백되는 일이 없습니다(tables.md 3.13).
- **트랜잭션**: `onResponseSaved`는 `MANDATORY`라 트랜잭션 없이 부르면 예외입니다. 응답 저장이 실패하면 알림 행도 남지 않습니다.
- 5분 재발송 제한(D-10)은 주민 알림 규칙이라 운영자 알림에는 적용하지 않습니다. 운영자 알림 행은 주민 알림의 5분 비교에도 들어가지 않습니다.
- **24시간 정리 (BE-22)**: 운영자 알림은 감지 시각이 아니라 알림을 만든 시각(`created_at`, 응답을 저장한 때)부터 24시간을 셉니다. 주민은 신고 전까지 언제든 응답할 수 있어서, 감지 다음 날 들어온 '실제 의심' 응답도 운영자에게 갑니다. 만든 뒤 24시간이 넘도록 못 보내면 `FAILED`("응답 알림을 만든 뒤 24시간 안에 보내지 못함")이고, 이벤트당 1회라 다시 만들지 않습니다.
- 테스트: `OperatorAlertDbTest`(만들기 규칙, 응답 저장을 거치는 흐름), `OperatorAlertDisabledDbTest`(설정이 비었을 때, 트랜잭션 밖 호출), `OperatorAlertConcurrencyDbTest`(동시 응답), `NotificationDispatchDbTest`(운영자 알림 발송), `OperatorAlertFlowDbTest`(감지 25시간 뒤 응답부터 발송까지의 흐름), `NotificationMessageFormatterTest`(문구)

문서에 근거가 없어 이 작업에서 정한 규칙 (결정 문서·화면 명세에 없음):

- **수신처 설정이 비면 만들지 않음**: `TELEGRAM_OPERATOR_CHAT_ID`(`app.telegram.operator-chat-id`)가 비어 있으면 행을 만들지 않습니다. 응답 저장은 그대로 성공합니다. 설정은 앱이 시작할 때 한 번 읽습니다.
- **발송 때 행의 chat_id 사용**: 주민 알림과 달리 보내기 직전에 수신처를 다시 읽지 않고, 만들 때 복사한 설정값으로 보냅니다. 설정은 재시작해야 바뀌어서 다시 읽을 이유가 적고, 행의 `chat_id`가 실제로 보낸 수신처로 남습니다. 운영자 채팅을 바꾸고 재시작해도 그 전에 만든 `PENDING` 행은 예전 채팅으로 갑니다.
- **문구**: 일반 텍스트(parse_mode 없음)이고, 감지 시각은 주민 알림과 같은 표기(날짜가 다르면 날짜, 연도가 다르면 연도)입니다. 경과("N분 전")는 붙이지 않습니다. 응답은 감지 뒤 언제든 올 수 있어서 감지 기준 경과가 붙으면 응답이 오래된 것처럼 읽히기 때문입니다.

    ```
    주민 실제 의심 응답
    201호 현관 · 23시 41분 감지
    주민이 '실제 의심 상황이에요'로 응답했어요
    운영자 웹: {FRONT_URL}/admin/?event={event_id}
    ```

- **링크 `/admin/?event=`**: 운영자 웹이 `?event=` 값을 읽어 침입 이벤트 화면에서 그 이벤트 상세를 엽니다(#101). 로그인 전이면 로그인한 뒤에 열리고, 없는 이벤트(404)면 오탐 신고 목록으로 갑니다.

한계:

- 예전 버전(운영자 알림을 모르는 앱)으로 되돌리면 그 앱의 발송 작업자는 `RESIDENT_INTRUSION`만 가져가서 운영자 알림 행은 `PENDING`으로 남습니다. 다시 올리면 나가고, 만든 뒤 24시간이 지났으면 `FAILED`입니다. 스키마 변경은 없습니다(V1에 type·CHECK가 있음).

## 카메라 수신 상태 (BE-18)

워커가 카메라마다 60초마다 보내는 heartbeat(`POST /api/cameras/{camera_id}/heartbeat`, contracts 3.5)를 받아 `camera` 행의 수신 상태 컬럼에 저장합니다. 코드는 `camera.heartbeat` 패키지, 명세는 openapi `reportHeartbeat`, 컬럼 규칙은 tables.md 3.5입니다. 인증은 워커 체인(`X-Worker-Key`)이고 JWT로는 401입니다. 마이그레이션은 없습니다(V1에 컬럼이 있음).

| 받은 값 | `last_frame_at` | `null_frame_since` | `last_fps` |
|---|---|---|---|
| 프레임 시각이 옴 | 받은 값(서버 시각보다 미래이거나 저장된 값보다 과거여도) | NULL로 지움 | 받은 값(소수 둘째 자리 반올림) |
| `null`, 프레임을 받은 적 없음 | NULL 그대로 | 처음 받은 시각을 유지, 없으면 지금 | 받은 값(보통 NULL) |
| `null`, 프레임을 받은 적 있음(워커 재시작) | 이전 값 유지 | 그대로(NULL) | 받은 값(보통 NULL) |

- `last_heartbeat_at`은 서버가 받은 시각(`Clock`, 초 단위), `worker_version`은 받은 값입니다. 같은 요청을 다시 보내도 `204`이고 `last_heartbeat_at`만 바뀝니다.
- 응답: `204`, 없는 카메라 `404 NOT_FOUND`, `fps` 0 미만·999.99 초과나 `worker_version`이 없거나 비었거나 30자 초과면 `400` + `errors`, 시각 형식 오류·본문 없음은 `400`. 정상 보고는 로그를 남기지 않습니다.
- **수신 상태 컬럼만 UPDATE 한 문장으로 바꿉니다**(`CameraHeartbeatRepository`). Camera 엔티티를 읽어 고치지 않으므로 heartbeat가 영역 수정(A06)의 `config_updated_at`이나 다른 컬럼을 덮어쓰지 않습니다. 행 하나만 잠깐 잠그고 다른 행은 잠그지 않아 교착이 생기지 않습니다. 반대로 영역 저장도 이 컬럼들을 엔티티로 쓰지 않습니다(BE-21 #114).
- 끊김 판단(1분 점검)과 운영자 장애·복구 알림(`OPERATOR_CAMERA_DOWN`·`OPERATOR_CAMERA_RECOVERED`)은 아직 구현 전입니다. `health_status`·`down_reason`·`health_changed_at`은 바꾸지 않습니다. 스케줄러 스레드 수도 그대로입니다.
- 테스트: `CameraHeartbeatDbTest`(저장 규칙, 검증, 다른 컬럼 유지, 영역 수정 뒤 값 유지), `WorkerApiSecurityTest`(워커 키·JWT)

문서에 근거가 없어 이 작업에서 정한 규칙 (contracts 3.5에 없음):

- **`last_heartbeat_at`은 서버 수신 시각**: 본문에 보낸 시각이 없고, "heartbeat 자체가 5분 넘게 안 옴"은 서버 기준으로만 판단할 수 있습니다.
- **`last_frame_at`과 `fps` 중 하나만 null이어도 받은 그대로 저장**: 막으면 워커는 실패 로그를 처음 한 번만 남겨서 heartbeat가 조용히 끊깁니다.
- **프레임 시각은 미래·과거여도 덮어씀**: 재생 모드와 `--speed` 시연에서 워커는 영상 시간 기준 시각을 보냅니다.
- **`fps` 0~999.99, 소수 둘째 자리 반올림, `worker_version` 1~30자**: DB 컬럼(`DECIMAL(5,2)`, `VARCHAR(30)`)에 맞춤. `fps`가 null이면 `last_fps`도 NULL입니다.
- **필드가 없으면 null과 같게 처리**: openapi는 세 필드를 `required`로 두고 워커도 모두 보냅니다. 서버만 너그럽게 받습니다.

한계:

- 재생 모드 워커의 `fps`는 영상 fps가 아니라 워커가 프레임을 기록한 횟수(구간을 기다리는 동안 부르는 횟수)로 세는 값이라 실시간 모드 값과 다릅니다. 저장만 하므로 지금은 영향이 없습니다.
