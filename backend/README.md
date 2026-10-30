# backend

Spring Boot 4.1 · Java 21 · Gradle · MySQL 8.4 · Flyway

## 실행

### 로컬

```bash
cd backend
docker compose up -d                                   # MySQL 8.4 (localhost:3306, DB villa_guard)
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun         # Windows PowerShell: $env:SPRING_PROFILES_ACTIVE="local"; ./gradlew bootRun
```

- `local` 프로필은 DB 접속 정보·JWT 키·워커 키에 개발용 기본값이 있어서 환경 변수 없이 뜹니다. 기본값은 로컬 전용입니다.
- 앱이 뜰 때 Flyway가 **스키마(`docs/schema.sql` → V1)와 시드(V1.1)**를 적용합니다. 이미 적용된 버전은 건너뜁니다.
  - DB가 꺼져 있으면 앱이 뜨지 않습니다. 먼저 `docker compose up -d`.
  - DB를 처음 상태로 되돌리려면 `docker compose down -v` → `docker compose up -d` → 앱 다시 기동.
- Swagger UI: http://localhost:8080/swagger-ui.html (`docs/openapi.yaml`을 그대로 띄움, local 프로필에서만)
- 상태 확인: `GET http://localhost:8080/health` → `{"status":"UP"}`

### 시드 계정 (local)

비밀번호는 모두 `villa1234!` (레포에 공개된 로컬 개발용 값)

| 아이디 | 역할 | 세대 | 이벤트 |
|---|---|---|---|
| `operator01` | 운영자 | - | 전체 10개 (공용 영역 포함) |
| `resident201` | 주민 | 201호 | 6개 (`zone-201-door`) |
| `resident202` | 주민 | 202호 | 3개 (`zone-202-door`, `zone-202-back`) |
| `resident101` | 주민 | 101호 | 없음 (빈 목록) |
| `resident102` | 주민 | 102호 | 없음 (빈 목록) |

- 이벤트 id는 `e0000000-0000-4000-8000-0000000000NN` (NN = 01~10). 알림 링크 `/events/{event_id}` 진입 확인에 씁니다.
  내용은 `src/main/resources/db/seed/V1_1__seed.sql`의 이벤트 표를 보세요.
- 시각은 적용한 시점 기준 상대값(10분 전, 1일 전 …)입니다. 날짜를 새로 맞추려면 DB를 초기화하고 다시 기동합니다.
- 클립은 `clip_key`만 있고 실제 파일은 없습니다(저장·재생 URL은 BE-9).

### 테스트

```bash
./gradlew test
```

| 종류 | DB | Docker |
|---|---|---|
| 웹·보안 테스트 (`@WebMvcTest`) | 없음 (저장소는 목) | 필요 없음 |
| DB 테스트 (`com.villaguard.db`) | Testcontainers MySQL 8.4 | **필요**. 꺼져 있으면 DB 테스트만 skipped로 건너뜀 |

- DB 테스트는 Flyway로 스키마·시드를 적용한 뒤 `ddl-auto=validate`로 엔티티와 테이블이 맞는지, 시드 건수, CHECK 제약, JDBC 시간대(KST)를 확인합니다.
- 처음 돌릴 때 `mysql:8.4` 이미지를 받느라 시간이 걸립니다(로컬 docker-compose와 같은 이미지).
- 레포에 CI가 없으므로 **스키마·엔티티를 바꾼 PR은 Docker를 켜고 테스트한 결과를 PR에 적어 주세요.** 결과에 skipped가 있으면 DB 테스트가 돌지 않은 것입니다.

### 배포용 jar

```bash
./gradlew bootJar      # build/libs/villa-guard-0.0.1-SNAPSHOT.jar 하나만 생김 → infra/deploy/app.jar
```

## 스키마 변경 (Flyway)

- `docs/schema.sql`은 빌드 때 `db/migration/V1__schema.sql`로 복사되어 적용됩니다.
- **한 번 적용된 파일은 고치지 않습니다** (주석 포함). 고치면 체크섬이 달라져 앱이 기동하지 않습니다.
- 테이블을 바꿀 때는 `src/main/resources/db/migration/V2__설명.sql`처럼 **다음 번호로 새 파일**을 추가하고 `docs/tables.md`에 반영합니다.
  - 파일 이름: `V<번호>__<설명>.sql` (밑줄 두 개). 번호는 정수로 이어서 씀(V2, V3 …). `V1_1`은 시드가 쓰고 있음
  - 같은 번호를 두 사람이 동시에 쓰면 충돌하니 PR 전에 main의 마지막 번호를 확인합니다.
- JPA는 테이블을 만들지 않습니다(`ddl-auto: none`). `ddl-auto`로 만들면 CHECK 제약이 빠지기 때문입니다(tables.md 1.1 A5).
- IDE에서 Gradle을 거치지 않고 실행하면 V1이 복사되지 않을 수 있습니다. IntelliJ는 기본값(Gradle로 빌드·실행)을 쓰세요.

## 환경 변수 (배포)

배포에서는 프로필 없이 실행하고 아래 값을 모두 환경 변수(`infra/deploy/.env`)로 넣습니다. 하나라도 없으면 기동하지 않습니다.

| 이름 | 설명 |
|---|---|
| `DB_URL` | `jdbc:mysql://<호스트>:3306/villa_guard?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8` (시간대 옵션 필수, tables.md 1장) |
| `DB_USER`, `DB_PASSWORD` | DB 계정 |
| `JWT_SECRET` | JWT 서명 키(HS256), 32바이트 이상 임의 문자열 |
| `WORKER_API_KEY` | AI 워커 키(`X-Worker-Key`), 32자 이상 임의 문자열 (contracts 1.1) |
| `SPRING_FLYWAY_ENABLED` | (선택) `true`면 기동할 때 스키마를 적용. **기본은 꺼짐**. 켜면 DB 없이는 앱이 뜨지 않고, DB 계정에 테이블 생성·변경 권한이 필요함 (BE-5와 정하는 중) |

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

## 패키지

```
com.villaguard
├─ auth          로그인 API
├─ user          건물·세대·사용자 엔티티, /api/me
├─ camera        카메라·감시영역·영역-세대 매핑 엔티티
├─ event         이벤트·열람·응답·신고·판정 엔티티
├─ notification  알림 작업(Outbox) 엔티티
├─ telegram      텔레그램 연결 코드 엔티티
├─ security      보안 체인, JWT 발급·검증, token_version 확인, 워커 키 필터, 401·403 응답
├─ config        설정값(app.jwt, app.worker)
└─ common        공통 오류 응답, /health
```

엔티티는 `docs/schema.sql` 13개 테이블을 그대로 매핑하며(BE-7), 상태를 바꾸는 메서드와 저장소(Repository)는 각 기능 작업에서 추가합니다.

- DB 기본값 컬럼(`created_at` 등)은 `@Generated`로 두어 INSERT에서 빠지고 DB가 세션 시간대(KST)로 채웁니다.
- `CHAR(36)`(이벤트 id)·`CHAR(60)`(비밀번호 해시)은 `columnDefinition`을 적어야 스키마 검증을 통과합니다. 이벤트 id를 참조하는 FK에도 붙입니다.
