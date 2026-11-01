# backend

Spring Boot 4.1 · Java 21 · Gradle · MySQL 8.4

## 실행

### 로컬

```bash
cd backend
docker compose up -d                                   # MySQL 8.4 (localhost:3306, DB villa_guard)
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun         # Windows PowerShell: $env:SPRING_PROFILES_ACTIVE="local"; ./gradlew bootRun
```

- `local` 프로필은 DB 접속 정보·JWT 키·워커 키에 개발용 기본값이 있어서 환경 변수 없이 뜹니다. 기본값은 로컬 전용입니다.
- 테이블 생성과 시드는 BE-7에서 추가합니다. 그 전에는 로그인할 계정이 없습니다.
- Swagger UI: http://localhost:8080/swagger-ui.html (`docs/openapi.yaml`을 그대로 띄움, local 프로필에서만)
- 상태 확인: `GET http://localhost:8080/health` → `{"status":"UP"}`

### 테스트

```bash
./gradlew test
```

DB 없이 돌아갑니다(웹 계층 + 실제 보안 설정, 저장소는 목).

### 배포용 jar

```bash
./gradlew bootJar      # build/libs/villa-guard-0.0.1-SNAPSHOT.jar 하나만 생김 → infra/deploy/app.jar
```

## 환경 변수 (배포)

배포에서는 프로필 없이 실행하고 아래 값을 모두 환경 변수(`infra/deploy/.env`)로 넣습니다. 하나라도 없으면 기동하지 않습니다.

| 이름 | 설명 |
|---|---|
| `DB_URL` | `jdbc:mysql://<호스트>:3306/villa_guard?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8` (시간대 옵션 필수, tables.md 1장) |
| `DB_USER`, `DB_PASSWORD` | DB 계정 |
| `JWT_SECRET` | JWT 서명 키(HS256), 32바이트 이상 임의 문자열 |
| `WORKER_API_KEY` | AI 워커 키(`X-Worker-Key`), 32자 이상 임의 문자열 (contracts 1.1) |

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
- 401·403은 리다이렉트 없이 JSON `{code, message}`로만 응답합니다. 알림 링크로 들어온 미로그인 사용자는 FE가 401을 받아 로그인 화면으로 보내고, 로그인 후 원래 이벤트 화면으로 돌려보냅니다.

## 패키지

```
com.villaguard
├─ auth        로그인 API
├─ user        사용자·세대·건물 엔티티(BE-3에 필요한 컬럼만, 나머지는 BE-7), /api/me
├─ security    보안 체인, JWT 발급·검증, token_version 확인, 워커 키 필터, 401·403 응답
├─ config      설정값(app.jwt, app.worker)
└─ common      공통 오류 응답, /health
```
