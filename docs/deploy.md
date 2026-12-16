# 배포 가이드 (BE-5)

> 상태: 실제 백엔드 1차 배포 완료 (2026-11-11, main 기준). 2026-11-13 BE-10·FE-5를 넣어 다시 배포하고 프론트 빌드를 올림(8.10). 2026-11-20 운영자 웹을 올리고 1차 통합을 진행함(8.9). 2026-12-12 주민 웹(U07)까지 반영(8.3). 2026-12-13 앱 jar에 BE-22·BE-15(V3)·BE-14(U02 API)를 반영(8.2). 2026-12-14 백엔드 미응답 필터와 주민 웹 홈 화면을 반영(8.1).
> 이 문서에는 IP, RDS 엔드포인트, 버킷 이름, 계정 ID, IAM 사용자 이름, 비밀번호, 비밀번호 해시, VPC 대역을 적지 않습니다. `<서버 IP>`처럼 자리만 표시합니다.

## 1. 목적과 범위

- 선배포의 목적은 실제 기능을 올리기 전에 **학과 AWS에서 배포 경로가 끝까지 이어지는지** 확인하는 것입니다.
- 확인 항목
    1. 휴대폰 브라우저(LTE)에서 `http://<서버 IP>` 접속
    2. Spring 앱에서 RDS MySQL 연결
    3. 액세스 키 없이 EC2 역할(인스턴스 프로파일)로 S3 읽기·쓰기
    4. 서버에서 바깥 HTTPS 연결(텔레그램 API)
    5. 메모리 사용량
- BE-3 코드가 아직 없어서 `infra/smoke/`의 최소 Spring 앱(스모크 앱)으로 확인했습니다. BE-3 코드가 main에 들어오면 jar만 바꿔 같은 배포 설정을 씁니다.
- 11/11부터 실제 백엔드로 교체했습니다(8장).

## 2. 구성

```
브라우저 ──HTTP 80──▶ [EC2]
                      ├─ nginx 컨테이너 (80)
                      │    ├─ /api/*, /health ──▶ app 컨테이너 (8080, 외부 비공개)
                      │    ├─ /admin/ ──▶ 정적 파일 (서버 web/admin/, 운영자 웹)
                      │    └─ 그 외   ──▶ 정적 파일 (서버 web/, 주민 웹)
                      └─ app 컨테이너 (Spring Boot, Java 21)
                           ├─ JDBC 3306 ──▶ RDS MySQL 8.4 (EC2 보안 그룹에서만 허용)
                           └─ 인스턴스 프로파일 ──▶ S3 (퍼블릭 차단)
```

- FE도 같은 Nginx에서 서빙합니다(같은 출처라 CORS가 필요 없고 HTTPS 페이지에서 HTTP API를 부르는 혼합 콘텐츠 문제도 없습니다).
- 시연은 HTTP로 했습니다. Route53·ACM은 쓸 수 없었고 443 개방 여부를 확인하지 못해 HTTP로 시연했습니다(한계, 결정 문서 D-14).

## 3. AWS 리소스 (학과 계정, 서울 리전)

모든 리소스 이름은 IAM 사용자 이름으로 시작해야 합니다. 학과 계정을 여러 조가 같이 써서 다른 조 리소스도 목록에 보이므로 항상 이름으로 걸러 봅니다.

| 리소스 | 설정 |
|---|---|
| 보안 그룹 `villa-guard-ec2-sg` | 인바운드 SSH 22 (배포 담당자 IP) · HTTP 80 (0.0.0.0/0) · HTTPS 443 (0.0.0.0/0). 아웃바운드 기본(전체 허용) |
| 보안 그룹 `villa-guard-rds-sg` | 인바운드 MySQL 3306, 소스는 `villa-guard-ec2-sg`만 |
| EC2 `<IAM 사용자>-villa-guard` | t3.small(2 vCPU, 2GiB), Ubuntu Server 24.04 LTS x86, gp3 30GiB, 퍼블릭 IP 자동 할당, 인스턴스 프로파일 `SafeInstanceProfile-<IAM 사용자>`, 키 페어 `villa-guard-key` |
| RDS `<IAM 사용자>-db` | MySQL 8.4, 프리 티어(샌드박스), 단일 AZ, db.t4g.micro, gp2 20GiB, 자동 조정 끔, 향상된 모니터링 끔, EC2 연결 안 함, 퍼블릭 액세스 예(학과 생성 조건), 자격 증명 자체 관리, DB `villa_guard`(utf8mb4) |
| S3 `<IAM 사용자>-s3` | 범용, 전역 네임스페이스, 모든 퍼블릭 액세스 차단, ACL 비활성화, 버전 관리 끔, SSE-S3 |

참고
- 보안 그룹 규칙은 저장 후 수정할 수 없습니다. 바꾸려면 새 보안 그룹을 만들어 EC2에 추가하거나 교체합니다(EC2 → 작업 → 보안 → 보안 그룹 변경).
- RDS 퍼블릭 액세스가 켜져 있어도 3306은 EC2 보안 그룹에서만 받으므로 외부에서 접속할 수 없습니다.
- 액세스 키는 발급할 수 없습니다. S3는 EC2 역할로만 접근합니다.
- 인스턴스 역할의 S3 권한은 Put·List·Get·Delete입니다(2026-11-12 EC2에서 aws-cli로 확인). ListBucket 권한이 있어 없는 키는 403이 아니라 404로 응답합니다(head-object는 `(404) Not Found`, get-object는 `NoSuchKey`). 11/12에 확인한 것은 head-object입니다.
- RDS 생성 시 스토리지를 gp3로 하면 권한 오류가 났고 gp2로 생성됐습니다.
- EC2는 매일 새벽 2시(KST)에 자동으로 중지됩니다(학과 설정). 자동으로 다시 켜지지 않으므로 쓰는 날 직접 켭니다(7장).
- EIP가 연결되어 있어 인스턴스를 다시 켜도 퍼블릭 IP가 바뀌지 않습니다.

## 4. 레포 파일

```
infra/
├─ smoke/                      선배포용 최소 Spring Boot 앱 (start.spring.io로 생성)
│  ├─ build.gradle             Java 21 · Spring Web · JDBC API · MySQL Driver
│  └─ src/main/
│     ├─ java/com/villaguard/smoke/
│     │  ├─ SmokeApplication.java
│     │  └─ HealthController.java
│     └─ resources/application.yml
└─ deploy/                     서버에 그대로 올리는 배포 묶음
   ├─ Dockerfile
   ├─ docker-compose.yml
   ├─ nginx.conf
   ├─ web/index.html
   ├─ .env.example             커밋함 (값 자리만 있음)
   ├─ .env                     커밋 안 함 (서버에서만 생성)
   └─ app.jar                  커밋 안 함 (로컬 빌드 결과를 복사)
```

| 파일 | 하는 일 |
|---|---|
| `HealthController.java` | `GET /api/health`. DB에 `SELECT 1`과 `SELECT VERSION()`을 보내 `{"status","time","db","db_version"}`을 돌려줍니다. DB 오류면 503과 `db: DOWN`, 오류 종류(`db_error`)를 돌려줍니다 |
| `application.yml` | DB 접속 정보를 환경 변수 `DB_URL`·`DB_USER`·`DB_PASSWORD`로 받습니다. 연결 풀 5개. `initialization-fail-timeout: -1`로 DB가 안 붙어도 앱은 떠서 `/api/health`로 원인을 볼 수 있습니다 |
| `Dockerfile` | `eclipse-temurin:21-jre`에 `app.jar`를 넣어 실행합니다. `TZ=Asia/Seoul`, `JAVA_OPTS="-Xms128m -Xmx512m -Duser.timezone=Asia/Seoul"` |
| `docker-compose.yml` | `app`(내부 8080만 노출, `.env` 읽음, 메모리 상한 768MiB)과 `nginx`(80 공개). 둘 다 `restart: unless-stopped`라 인스턴스를 다시 켜면 자동으로 뜹니다 |
| `nginx.conf` | `/api/`와 `/health`는 `app:8080`으로 프록시. `/admin/`은 `web/admin/`(운영자 웹, 없는 경로는 `/admin/index.html`)이고 `/admin`은 `/admin/`으로 301. 나머지는 `web/`(주민 웹, 없는 경로는 `/index.html`). 업로드 상한 60MB(클립 50MB보다 크게 두어 초과 요청을 Spring이 계약대로 413으로 응답) |
| `web/index.html` | 선배포용 페이지. 접속하면 `/api/health`를 불러 "서버와 DB 모두 정상이에요." 또는 실패 원인을 보여 줍니다. 실제 백엔드에는 `/api/health`가 없어 401이 나고 "DB 연결에 문제"로 보입니다. 서버 `web/`은 2026-11-13부터 프론트 빌드(FE-5)로 바뀌었고(6.2), 레포의 이 파일은 그대로 둡니다 |
| `.env.example` | 키 이름과 자리만 있음: `DB_URL`(`jdbc:mysql://<RDS 엔드포인트>:3306/villa_guard?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8`), `DB_USER`, `DB_PASSWORD`, `JWT_SECRET`, `WORKER_API_KEY`, `SPRING_FLYWAY_ENABLED`, `CLIP_S3_BUCKET`, `AWS_REGION`, `TELEGRAM_BOT_TOKEN`, `TELEGRAM_BOT_USERNAME`, `TELEGRAM_OPERATOR_CHAT_ID`, `FRONT_URL`, `CLIP_RETENTION_MODE` |

`.gitignore`(레포 루트)에 `infra/deploy/.env`, `infra/deploy/app.jar`, `*.pem`을 추가했습니다. 루트 `.gitignore`의 `.env`·`!.env.example` 규칙과 `infra/smoke/.gitignore`의 `build/` 규칙도 함께 적용됩니다.

11/11부터 `app.jar`는 스모크 앱이 아니라 실제 백엔드(`backend/`)에서 빌드합니다(5.1). 실제 앱의 헬스 경로는 `GET /health` 하나이고 `{"status":"UP"}`만 돌려줍니다(DB는 확인하지 않음).

## 5. 처음 배포하는 절차

### 5.1 로컬 (Windows PowerShell)

```powershell
# jar 빌드 (backend에서, main 최신 기준). -plain jar는 만들지 않음
./gradlew cleanTest test   # skipped 0인지 확인 (Docker Desktop 켜고). cleanTest는 UP-TO-DATE로 건너뛰지 않게
./gradlew bootJar
copy build\libs\villa-guard-0.0.1-SNAPSHOT.jar ..\infra\deploy\app.jar

# 키 파일 권한 정리 (처음 한 번)
icacls $env:USERPROFILE\.ssh\villa-guard-key.pem /inheritance:r
icacls $env:USERPROFILE\.ssh\villa-guard-key.pem /grant:r "$($env:USERNAME):(R)"

# 접속 (처음이면 yes)
ssh -i ~/.ssh/villa-guard-key.pem ubuntu@<서버 IP>
```

키 파일은 `C:\Users\<사용자>\.ssh\`에 두고 레포·채팅·노션·AI에 올리지 않습니다.

### 5.2 서버 기본 설정 (처음 한 번)

```bash
sudo apt update && sudo apt upgrade -y
sudo timedatectl set-timezone Asia/Seoul
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile
sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker ubuntu
exit   # 다시 접속해야 docker 권한이 적용됨
```

확인: `timedatectl | grep "Time zone"`, `free -h`(Swap 2.0Gi), `docker --version`, `docker compose version`, `docker run --rm hello-world`

### 5.3 연결 확인과 DB 생성 (처음 한 번)

```bash
# RDS: 비밀번호는 입력 창에만 입력
docker run --rm -it mysql:8.4 mysql -h <RDS 엔드포인트> -u admin -p
#   SELECT VERSION();
#   CREATE DATABASE villa_guard CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
#   SHOW DATABASES;

# S3: 역할로 읽기·쓰기·삭제
docker run --rm --network host amazon/aws-cli s3 ls s3://<버킷 이름>
echo smoke > /tmp/smoke.txt
docker run --rm --network host -v /tmp:/w amazon/aws-cli s3 cp /w/smoke.txt s3://<버킷 이름>/smoke/smoke.txt
docker run --rm --network host amazon/aws-cli s3 rm s3://<버킷 이름>/smoke/smoke.txt

# 바깥 HTTPS (200 또는 302면 정상. api.telegram.org 첫 화면은 302로 넘겨 줌)
curl -s -o /dev/null -w "%{http_code}\n" https://api.telegram.org
```

앱 전용 DB 계정 `villa_app` (admin은 앱에 쓰지 않음)

```bash
# admin으로 접속해서 만듦. 호스트는 EC2가 있는 VPC 대역만
docker run --rm -it mysql:8.4 mysql -h <RDS 엔드포인트> -u admin -p
#   CREATE USER 'villa_app'@'<VPC 대역>.%' IDENTIFIED BY '<앱 DB 비밀번호>';
#   GRANT ALL PRIVILEGES ON villa_guard.* TO 'villa_app'@'<VPC 대역>.%';

# 접속 확인 (EC2에서)
docker run --rm -it mysql:8.4 mysql -h <RDS 엔드포인트> -u villa_app -p villa_guard
#   SELECT CURRENT_USER();
#   SHOW TABLES;   -- 첫 기동 전에는 비어 있어야 함
```

- Flyway(스키마·시드 적용)도 이 계정으로 돌아서 `villa_guard.*` 전체 권한을 줍니다.
- 첫 기동 전에 `villa_guard`가 비어 있는지 확인합니다. `flyway_schema_history` 없이 테이블만 있으면 Flyway가 기동을 멈춥니다.
- mysql 컨테이너는 `--rm`이라 접속 기록이 서버에 남지 않습니다.

### 5.4 앱 올리기

로컬 PowerShell에서 (서버에 `~/villa-guard`를 미리 만들지 않습니다)

```powershell
scp -i ~/.ssh/villa-guard-key.pem -r D:\dev\villa-guard\infra\deploy ubuntu@<서버 IP>:~/villa-guard
```

서버에서

```bash
cd ~/villa-guard
cp .env.example .env
sed -i 's/\r$//' .env    # Windows에서 올린 파일은 줄 끝에 \r이 붙을 수 있음
# 비밀 키는 서버에서 만들어 바로 넣음 (값이 화면과 명령 기록에 남지 않음, 64자)
sed -i "s|^JWT_SECRET=.*|JWT_SECRET=$(openssl rand -hex 32)|" .env
sed -i "s|^WORKER_API_KEY=.*|WORKER_API_KEY=$(openssl rand -hex 32)|" .env
nano .env            # DB_URL의 <RDS 엔드포인트>, DB_USER=villa_app, DB_PASSWORD, CLIP_S3_BUCKET, AWS_REGION (꺾쇠까지 지움)
chmod 600 .env
```

- `SPRING_PROFILES_ACTIVE`는 넣지 않습니다. 기본 프로필로 뜨고 스키마(V1)와 기본 시드(V1.1, V1.3)만 적용됩니다. 샘플 시드(`db/seed-sample`)는 local 프로필에서만 들어갑니다.
- 워커 키는 워커 담당에게 채팅이 아닌 방법으로 따로 전달합니다.

기동에 꼭 필요한 값 (없거나 조건에 안 맞으면 앱이 뜨지 않음)

| 키 | 조건 |
|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | 기본값 없음. 기동 때 Flyway가 DB에 붙어야 함 |
| `JWT_SECRET` | 32바이트 이상 |
| `WORKER_API_KEY` | 32자 이상 |
| `CLIP_S3_BUCKET` | 클립 저장소 기본값이 S3라 필수 |
| `FRONT_URL` | `TELEGRAM_BOT_TOKEN`과 `TELEGRAM_BOT_USERNAME`이 둘 다 있으면 필수. `http://<서버 IP>` (끝에 `/` 없이) |
| `CLIP_RETENTION_MODE` | 없거나 비어 있거나 `off`면 꺼짐, `dry-run`은 지울 대상만 로그(대상 건수, 판정 대기 신고 건수, 앞 10건 이벤트 id), `delete`는 실제 삭제. 대문자(`DELETE`)나 `dry_run`도 같은 값으로 읽지만 오타 같은 모르는 값이면 앱이 뜨지 않고 재시작을 반복(`restart: unless-stopped`). 작업은 기동 5분 뒤부터 1시간마다 돎. 켤 때는 `dry-run`으로 로그를 본 뒤 `delete`. 배포 서버는 `off`(8.5) |

`AWS_REGION`과 텔레그램 값은 비어 있어도 뜹니다. 텔레그램 토큰이나 봇 이름이 비면 텔레그램만 꺼집니다.

시드 비밀번호를 바꾸기 전에는 밖에서 로그인할 수 없게 nginx를 끈 채 앱만 띄웁니다.

```bash
docker compose stop nginx          # 이미 떠 있으면
docker compose up -d --build app
docker compose logs -f app         # Flyway가 1, 1.1, 1.3을 적용하고 Started 로그가 나오면 Ctrl+C
```

### 5.5 시드 계정 비밀번호 변경 (첫 기동 직후)

시드 계정(`operator01`, `resident101`·`201`·`202`·`102`)의 비밀번호는 레포에 공개된 값이라 첫 기동 직후 바꿉니다. 해시는 BCrypt(cost 10, 60자)입니다.

```bash
# 해시 만들기. 비밀번호는 프롬프트에만 두 번 입력. 출력 "x:" 뒤 60자가 해시 ($2y$도 Spring BCrypt가 받음)
docker run --rm -it httpd:2.4-alpine htpasswd -nBC 10 x

# 7장 "DB 접속"으로 접속한 뒤
#   UPDATE users
#      SET password_hash = '<새 BCrypt 해시>',
#          token_version = token_version + 1
#    WHERE login_id = '<로그인 아이디>';      -- 계정마다 반복
#   SELECT login_id, LEFT(password_hash, 7), token_version FROM users;
```

```bash
docker compose up -d                # nginx 켜기
docker compose ps                   # app, nginx 모두 Up
```

- 새 비밀번호와 해시는 레포·채팅에 두지 않습니다. 비밀번호를 바꾸기 전에는 서버 주소를 공유하지 않습니다.
- `token_version`을 올리면 그 계정의 기존 토큰은 모두 거부됩니다(D-09).

### 5.6 확인

```bash
curl -s localhost/health     # {"status":"UP"} (앱이 떠 있는지만 봄, DB는 확인하지 않음)
free -h
docker stats --no-stream
```

```bash
# 7장 "DB 접속"으로 접속한 뒤
#   SELECT version, success FROM flyway_schema_history;   -- 1, 1.1, 1.3 모두 1
#   SELECT login_id, created_at FROM users;               -- 첫 기동 시각과 같은 한국 시간
```

앱 연결의 DB 시각은 시드 행의 `created_at`이 한국 시간인지로 확인합니다(시드는 앱 연결에서 Flyway가 넣어 `DEFAULT CURRENT_TIMESTAMP`가 앱 세션 시간대로 채워짐). `DB_URL`의 `connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true`가 세션 시간대를 맞추며 이 옵션이 없으면 RDS 기본값(UTC)이라 `DEFAULT CURRENT_TIMESTAMP` 컬럼이 9시간 어긋납니다(tables.md 1장). mysql 클라이언트로 직접 접속하면 세션이 UTC인 것이 정상입니다.

브라우저와 휴대폰(LTE)에서 `http://<서버 IP>/health` 접속 → `{"status":"UP"}`. 운영자·주민 계정으로 로그인(`POST /api/auth/login`)되는지 확인합니다. 첫 화면(`http://<서버 IP>`)은 프론트 빌드 전까지 선배포용 페이지라 "DB 연결에 문제"로 보입니다(4장 `web/index.html`). 프론트 빌드를 올리는 법은 6.2에 있습니다.

## 6. 다시 배포

서버에 이미 `~/villa-guard`가 있으므로 `scp -r`로 폴더를 다시 올리지 않고 바뀐 파일만 올립니다.

앱 jar와 주민 웹을 같이 올릴 때는 jar를 먼저 올려 새 API를 확인한 뒤 주민 웹(6.2)을 올립니다. 되돌릴 때는 반대로 주민 웹을 먼저, jar를 나중에 되돌립니다. 새 화면이 예전 jar에 없는 API를 부르지 않게 하기 위해서입니다.

올리기 전에 서버에서 시작 시각을 적어 두고 지금 jar를 백업합니다. 시작 시각은 RDS 시점 복원이 필요할 때 기준이 됩니다.

```bash
TZ=Asia/Seoul date
cd ~/villa-guard
cp app.jar app.jar.before-<작업>   # 되돌릴 때 씀
```

- `<작업>`은 배포마다 다른 이름을 씁니다(예: be15). 같은 이름을 다시 쓰면 앞 백업을 덮어씁니다.

마이그레이션이 있는 배포는 배포 DB에서 backend/README "스키마 변경 (Flyway)" 절의 확인 SELECT를 먼저 실행하고(V3 기준이라 다음 마이그레이션 때는 그 파일에 맞게 바꿈), 보내지 않은 알림이 있는지 봅니다. `PENDING`이 있으면 다시 시작한 뒤 발송될 수 있습니다.

```sql
SELECT id, type, level, created_at FROM notification WHERE status = 'PENDING';
```

```powershell
# backend에서 (main 최신 기준). -plain jar는 만들지 않음
./gradlew cleanTest test   # UP-TO-DATE로 건너뛰지 않게
./gradlew bootJar
copy build\libs\villa-guard-0.0.1-SNAPSHOT.jar ..\infra\deploy\app.jar
(Get-FileHash ..\infra\deploy\app.jar -Algorithm SHA256).Hash
scp -i ~/.ssh/villa-guard-key.pem D:\dev\villa-guard\infra\deploy\app.jar ubuntu@<서버 IP>:~/villa-guard/
# .env.example이 바뀐 경우만
scp -i ~/.ssh/villa-guard-key.pem D:\dev\villa-guard\infra\deploy\.env.example ubuntu@<서버 IP>:~/villa-guard/
# nginx.conf가 바뀐 경우만
scp -i ~/.ssh/villa-guard-key.pem D:\dev\villa-guard\infra\deploy\nginx.conf ubuntu@<서버 IP>:~/villa-guard/
```

```bash
cd ~/villa-guard
sha256sum app.jar                # 내 PC의 Get-FileHash 값과 같은지 보고(대소문자는 무시) 다음 줄 실행
docker compose up -d --build app
docker compose logs -f app       # 오류 없는지 보고 Ctrl+C
docker compose logs --since 5m app | grep -E "Migrating schema|Successfully applied|텔레그램|Started|ERROR"   # 시작 확인
```

`Started`와 `/health`만으로는 새 jar가 떴는지 알 수 없습니다. 이번 배포에서 바뀐 API를 주민 토큰으로 한 번 불러 확인합니다. `read` 줄은 따로 실행합니다(같이 붙여 넣으면 다음 줄이 비밀번호로 들어감).

```bash
read -rs -p "비밀번호: " P; echo
```

```bash
J='Content-Type: application/json'
T=$(printf '{"login_id":"resident201","password":"%s"}' "$P" | curl -s -H "$J" --data-binary @- localhost/api/auth/login | grep -o '"access_token":"[^"]*"' | cut -d'"' -f4); unset P; echo ${#T}   # 토큰 길이. 0이면 로그인 실패
A="Authorization: Bearer $T"; unset T
curl -s -H "$A" localhost/api/<바뀐 경로> | grep -c '"<새 필드>"'   # 1이면 새 jar, 0이면 예전 jar인지 확인
unset A J
```

- 비밀번호에 `"`나 `\`가 들어 있으면 printf로 만든 JSON이 깨져 로그인이 실패합니다(토큰 길이 0).
- 예: 2026-12-14 배포는 `/api/me/home`의 `unanswered_events`로 확인했습니다(8.1).

되돌리기 (주민 웹도 같이 올렸으면 6.2의 되돌리기를 먼저)

```bash
cd ~/villa-guard
cp app.jar.before-<작업> app.jar
docker compose up -d --build app
```

- 새 마이그레이션이 들어간 배포는 jar만 되돌려도 되는지 backend/README "스키마 변경 (Flyway)" 절에서 먼저 확인합니다. V3 뒤에 `notification.level`을 넣지 않는 BE-13 이전 jar를 쓰면 주민 알림 저장이 실패하고 같은 트랜잭션의 이벤트 저장도 함께 실패합니다. BE-13이 들어간 jar로는 되돌릴 수 있습니다.

그 밖에 확인할 것

- `.env.example`에 새 키가 생겼으면 `.env`에 옮겨 적고 `sed -i 's/\r$//' .env`를 한 번 더 실행합니다.
- 환경 변수(`.env`)만 바꿨으면 `docker compose up -d --force-recreate app`으로 컨테이너를 다시 만듭니다.
- `nginx.conf`를 바꿨으면 올린 뒤 `docker compose restart nginx`로 설정을 다시 읽게 하고(`web/`과 달리 바로 반영되지 않음), `docker compose logs nginx`에 오류가 없는지 확인합니다.
- 운영자 웹(6.3)을 먼저 `web/admin/`에 올린 뒤 `nginx.conf`를 올리고 nginx를 다시 시작합니다. 반대로 하면 그 사이 `/admin/`이 500이 납니다.
- 앱은 떴는데(`Started` 로그) `/health`만 502면 `docker compose restart nginx`를 실행합니다.

### 6.1 텔레그램 붙이기

1. `.env`에 시연용 봇의 `TELEGRAM_BOT_TOKEN`·`TELEGRAM_BOT_USERNAME`(@ 없이)과 `FRONT_URL`(`http://<서버 IP>`, 끝에 `/` 없이)을 넣습니다. `TELEGRAM_OPERATOR_CHAT_ID`에는 운영자 알림(D-10, BE-16)을 받을 사람의 텔레그램 숫자 ID를 넣습니다. 비워 두면 운영자 알림을 만들지 않습니다.
2. `docker compose up -d --force-recreate app`
3. `docker compose logs app`에서 "텔레그램 polling 시작"을 확인합니다.
4. 주민 계정으로 로그인해 받은 토큰으로 `POST /api/me/telegram`을 부르고, 응답의 `deep_link`를 휴대폰에서 열어 봇에서 시작을 누릅니다.
5. `GET /api/me/telegram`의 `status`가 `LINKED`이면 연결된 것입니다.

- 운영자 chat_id 얻는 법: 받을 사람이 먼저 시연용 봇에서 시작(Start)을 누릅니다. 누르지 않으면 봇이 보낼 수 없어 알림이 FAILED가 됩니다. 그다음 텔레그램에서 인증 표시가 있는 @userinfobot에 메시지를 보내 숫자 ID를 확인합니다. 이름만 비슷한 가짜 봇이 있으니 인증 표시를 확인합니다.
- chat_id는 채팅·파일에 남기지 않고 서버 `.env`에만 넣습니다. 넣은 뒤 `docker compose up -d --force-recreate app`.
- 개발용 봇과 시연용 봇은 토큰을 따로 씁니다. 같은 토큰을 두 서버(로컬과 EC2 등)에서 동시에 켜지 않습니다(polling이 서로 충돌).
- 토큰은 `.env`에만 넣고 레포·채팅·로그에 남기지 않습니다.

### 6.2 주민 웹 올리기

로컬 PowerShell에서 (`frontend/user`, main 최신 기준)

빌드 전에 `frontend/user`의 `.env` 파일과 `VITE_` 환경 변수에 `VITE_ENABLE_DEMO=true`가 없는지 확인합니다.

```powershell
npm ci
npm run lint
npm test
npm run build      # VITE_API_BASE_URL은 비움(같은 출처 /api). VITE_OPERATOR_PHONE은 비워서 배포함
```

서버에서 (임시 폴더가 이미 있으면 scp가 그 안에 `dist` 폴더를 하나 더 만들므로 먼저 지움)

```bash
rm -rf ~/dist-new
```

로컬 PowerShell에서 (`dist` 폴더째 올림. PowerShell에서는 `dist/*`를 쓰지 않음)

```powershell
scp -i ~/.ssh/villa-guard-key.pem -r D:\dev\villa-guard\frontend\user\dist ubuntu@<서버 IP>:~/dist-new
```

서버에서

```bash
# 올리기 전 백업 (<작업>은 이번 배포 이름, 예: u07)
cp -a ~/villa-guard/web ~/web-before-<작업>
# 예전 index.html·assets 지우기 (web 폴더와 web/admin/은 남김)
find ~/villa-guard/web -mindepth 1 -maxdepth 1 ! -name admin -exec rm -rf {} +
cp -r ~/dist-new/. ~/villa-guard/web/
rm -rf ~/dist-new
```

- `<작업>`은 배포마다 다른 이름을 씁니다. 같은 이름 폴더가 이미 있으면 그 안에 `web/`이 하나 더 생겨 백업이 섞입니다.
- `rm -rf ~/villa-guard/web/*`를 쓰지 않는 것은 `web/admin/`(운영자 웹, 6.3)까지 지우지 않기 위해서입니다.
- `web/`은 nginx 컨테이너에 폴더째 연결(`./web:/usr/share/nginx/html:ro`)되어 있어 nginx를 다시 시작하지 않아도 바로 반영됩니다.
- 레포의 `infra/deploy/web/index.html`(선배포용)은 바꾸지 않습니다. 서버 `web/`만 교체합니다.
- 확인: `http://<서버 IP>`에서 로그인 화면, `/events/<이벤트 id>` 같은 화면 주소에서 새로고침해도 404가 나지 않는지(nginx `try_files`).
- 되돌리기 (`web/admin/`은 그대로 두고 주민 웹만 백업으로)

```bash
find ~/villa-guard/web -mindepth 1 -maxdepth 1 ! -name admin -exec rm -rf {} +
find ~/web-before-<작업> -mindepth 1 -maxdepth 1 ! -name admin -exec cp -a {} ~/villa-guard/web/ \;
```

### 6.3 운영자 웹 올리기

운영자 웹은 같은 서버의 `/admin/`에서 서빙합니다(빌드의 `base`가 `/admin/`). 서버 `web/admin/`에 올립니다.

로컬 PowerShell에서 (`frontend/admin`, main 최신 기준)

```powershell
npm ci
npm run lint
npm test
npm run build      # VITE_API_BASE_URL은 비움(같은 출처 /api). 데모 버튼은 배포 빌드에서 자동으로 숨겨짐
```

서버에서 (임시 폴더가 이미 있으면 scp가 그 안에 `dist` 폴더를 하나 더 만들므로 먼저 지움)

```bash
rm -rf ~/dist-admin
```

로컬 PowerShell에서

```powershell
scp -i ~/.ssh/villa-guard-key.pem -r D:\dev\villa-guard\frontend\admin\dist ubuntu@<서버 IP>:~/dist-admin
```

서버에서

```bash
cp -a ~/villa-guard/web ~/web-before-<작업>   # 6.2와 함께 올리면 백업은 한 번만, 이름은 6.2와 같은 규칙
mkdir -p ~/villa-guard/web/admin
rm -rf ~/villa-guard/web/admin/*      # 예전 운영자 index.html·assets 지우기
cp -r ~/dist-admin/. ~/villa-guard/web/admin/
rm -rf ~/dist-admin
```

- 6.2와 같이 nginx를 다시 시작하지 않아도 바로 반영됩니다. 단, `/admin/` 경로 설정이 있는 `nginx.conf`가 서버에 올라가 있어야 합니다(6장).
- 확인: `http://<서버 IP>/admin/`에서 운영자 로그인 화면. `http://<서버 IP>/admin`은 `/admin/`으로 넘어갑니다.
- 운영자 웹을 먼저 `web/admin/`에 올린 뒤 `nginx.conf`를 올리고 nginx를 다시 시작합니다(6장). 반대로 하면 그 사이 `/admin/`이 500이 납니다.
- 되돌리기: `rm -rf ~/villa-guard/web/admin/*` 뒤 `cp -a ~/web-before-<작업>/admin/. ~/villa-guard/web/admin/`

## 7. 운영 메모

DB 접속 (EC2의 `~/villa-guard`에서)

서버에는 mysql 클라이언트가 없어 `mysql:8.4` 컨테이너로 접속합니다. 값은 `.env`에서 변수로 읽어 화면과 기록에 남기지 않습니다.

```bash
cd ~/villa-guard
H=$(grep '^DB_URL=' .env | sed -E 's#^DB_URL=jdbc:mysql://([^:/]+).*#\1#')
U=$(grep '^DB_USER=' .env | cut -d= -f2-)
export MYSQL_PWD=$(grep '^DB_PASSWORD=' .env | cut -d= -f2-)
docker run -it --rm -e MYSQL_PWD mysql:8.4 mysql -h "$H" -u "$U" --default-character-set=utf8mb4 villa_guard
```

- 끝나면 `unset H U MYSQL_PWD`를 실행합니다.
- 한 번만 조회할 때는 `-it` 없이 끝에 `-e "SELECT …"`를 붙입니다.
- mysql 창의 `NOW()`는 UTC이고 앱이 저장한 컬럼 값은 KST입니다.

| 상황 | 방법 |
|---|---|
| 인스턴스 켜기·끄기 | EC2 → 인스턴스 ID → 오른쪽 위 **인스턴스 상태** → 시작·중지. 주황색 "인스턴스 시작" 버튼은 새 인스턴스 생성이라 누르지 않음. "인스턴스 종료"는 삭제 |
| 쓰는 날 아침 | 새벽 2시에 자동 중지되고 다시 켜지지 않으므로 인스턴스를 시작한 뒤 `http://<서버 IP>/health`가 `{"status":"UP"}`인지 확인. 시연일은 1시간 전까지 켜고 `/health` 확인(D-14) |
| 다시 켠 뒤 | 컨테이너는 자동으로 뜸(`restart: unless-stopped`). EIP라 IP는 그대로 |
| 로그 | `docker compose logs -f app`, `docker compose logs nginx` |
| 다른 장소에서 SSH | 22번은 배포 담당자 IP만 허용. 필요하면 SSH 전용 보안 그룹을 새로 만들어 EC2에 추가 |
| RDS 직접 접속 | 노트북에서는 안 됨(EC2에서만 허용). 필요하면 EC2를 거치는 SSH 터널 사용 |

문제 해결

| 증상 | 확인 |
|---|---|
| SSH `Connection timed out` | 현재 IP가 보안 그룹 22번 규칙과 같은지 |
| SSH `UNPROTECTED PRIVATE KEY FILE` | 5.1의 `icacls` 두 줄 다시 실행 |
| app이 재시작을 반복하거나 `/health`가 502 | `docker compose logs app`에서 DB 연결(`.env`의 엔드포인트·계정·비밀번호·DB 이름, RDS 보안 그룹), Flyway 오류, 필수 환경 변수 오류(5.4 표) 확인 |
| 502 Bad Gateway | 앱 기동 중일 수 있음. 30초 뒤 다시, 계속되면 `docker compose logs app` |
| 브라우저 접속 안 됨 | 서버에서 `curl localhost`가 되는지, 주소가 `http://`인지 |
| S3 `AccessDenied` | 인스턴스 프로파일 연결 여부, 버킷 이름 |

### 7.1 테스트 이벤트 지우기

확인용으로 만든 이벤트(예: `model_version`이 `manual-test`)를 지웁니다. `event`를 참조하는 테이블(`operator_verdict`, `fp_report`, `user_response`, `event_view`, `notification`)부터 지우고 마지막에 `event`를 지웁니다. `fp_report`가 `user_response`를 참조하므로 `fp_report`를 먼저 지웁니다.

7장 "DB 접속"으로 접속한 뒤 아래를 실행합니다.

```sql
-- 1) 대상 확인: 1행이어야 함. 2행 이상이면 아래 "여러 건일 때"로. clip_key가 NULL이 아니면 값을 적어 두고 COMMIT 뒤 S3 클립도 지움(아래)
SELECT id, zone_id, started_at, clip_key, clip_uploaded_at
  FROM event WHERE model_version = 'manual-test';

-- 2) 지우기 전 행 수
SET @eid = (SELECT id FROM event WHERE model_version = 'manual-test');
SELECT 'operator_verdict' t, COUNT(*) n FROM operator_verdict WHERE event_id = @eid
UNION ALL SELECT 'fp_report',     COUNT(*) FROM fp_report     WHERE event_id = @eid
UNION ALL SELECT 'user_response', COUNT(*) FROM user_response WHERE event_id = @eid
UNION ALL SELECT 'event_view',    COUNT(*) FROM event_view    WHERE event_id = @eid
UNION ALL SELECT 'notification',  COUNT(*) FROM notification  WHERE event_id = @eid
UNION ALL SELECT 'event',         COUNT(*) FROM event         WHERE id = @eid;

-- 3) 한 트랜잭션으로 삭제
START TRANSACTION;
DELETE FROM operator_verdict WHERE event_id = @eid;
DELETE FROM fp_report        WHERE event_id = @eid;
DELETE FROM user_response    WHERE event_id = @eid;
DELETE FROM event_view       WHERE event_id = @eid;
DELETE FROM notification     WHERE event_id = @eid;
DELETE FROM event            WHERE id = @eid AND model_version = 'manual-test';
```

각 DELETE의 영향 행 수가 2)와 같은지 확인한 뒤 따로 입력합니다. 같으면 `COMMIT;`, 다르면 `ROLLBACK;`입니다.

```sql
COMMIT;
```

```sql
ROLLBACK;
```

- 블록을 통째로 붙여 넣지 말고 한 줄씩 실행합니다.
- `@eid`는 접속(세션) 변수라 1)~3)을 같은 mysql 접속 안에서 실행합니다.
- 2행 이상이면 `SET`이 오류를 내므로 아래 "여러 건일 때"를 씁니다.
- 이벤트 id는 문서·채팅에 남기지 않습니다.

여러 건일 때는 `@eid` 대신 `model_version`으로 묶어 같은 순서로 지웁니다. 먼저 지우기 전 행 수를 봅니다. `events`가 만든 이벤트 수와 다르면 멈춥니다.

```sql
SELECT COUNT(*) AS events, COUNT(clip_key) AS clips FROM event WHERE model_version = 'manual-test';
SELECT 'operator_verdict' t, COUNT(*) n FROM operator_verdict WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test')
UNION ALL SELECT 'fp_report',     COUNT(*) FROM fp_report     WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test')
UNION ALL SELECT 'user_response', COUNT(*) FROM user_response WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test')
UNION ALL SELECT 'event_view',    COUNT(*) FROM event_view    WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test')
UNION ALL SELECT 'notification',  COUNT(*) FROM notification  WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test')
UNION ALL SELECT 'event',         COUNT(*) FROM event         WHERE model_version = 'manual-test';
```

`clips`가 0이 아니면 `SELECT clip_key FROM event WHERE model_version = 'manual-test' AND clip_key IS NOT NULL;`로 값을 모두 적어 두고 COMMIT 뒤 S3 클립도 하나씩 지웁니다(아래).

트랜잭션 시작은 따로 실행하고 `Query OK`를 본 뒤 다음으로 갑니다.

```sql
START TRANSACTION;
```

블록을 통째로 붙여 넣지 말고 한 줄씩 실행하고, 줄마다 영향 행 수를 위에서 본 행 수와 비교합니다.

```sql
DELETE FROM operator_verdict WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test');
DELETE FROM fp_report        WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test');
DELETE FROM user_response    WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test');
DELETE FROM event_view       WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test');
DELETE FROM notification     WHERE event_id IN (SELECT id FROM event WHERE model_version = 'manual-test');
DELETE FROM event            WHERE model_version = 'manual-test';
```

각 DELETE의 영향 행 수가 위에서 본 행 수와 모두 같으면 `COMMIT;`, 하나라도 다르면 `ROLLBACK;`을 따로 입력합니다.

`clip_key`가 있었으면 S3 클립도 지웁니다. 서버의 `~/villa-guard`에서 (버킷 이름이 화면에 나오지 않게 `.env`에서 읽음)

```bash
cd ~/villa-guard
B=$(grep '^CLIP_S3_BUCKET=' .env | cut -d= -f2)
docker run --rm --network host amazon/aws-cli s3 rm "s3://$B/<clip_key>"
docker run --rm --network host amazon/aws-cli s3api head-object --bucket "$B" --key <clip_key>
```

- `s3 rm`은 없는 키도 오류 없이 `delete:`를 보여 주므로, 지워졌는지는 `head-object`가 `(404) Not Found`로 끝나는지로 확인합니다(3장 참고: ListBucket 권한이 있어 403이 아니라 404).
- `clip_key`는 1)에서 본 값을 그대로 씁니다. 문서·채팅에 남기지 않습니다.

## 8. 배포 확인 기록

### 8.1 다시 배포: 미응답 필터와 주민 웹 홈 화면 (2026-12-14, main cbd939a)

| 항목 | 결과 |
|---|---|
| 배포 기준 | main cbd939a. 앱 jar의 백엔드 변경은 #121의 b52a937 하나(목록 API `?unanswered=true`, 홈 API `unanswered_events`). 주민 웹은 #121 홈 화면과 #122(더보기, 응답 안내, 최근 알림 건수 표시 제거). 운영자 웹은 2026-12-11 배포 그대로(8.4). `nginx.conf`·`.env.example` 변경 없음 |
| 테스트 | 백엔드 706개, 실패·오류·skipped 0. 주민 웹 lint 통과, 테스트 30개 통과, build 성공 |
| 시작 시각 | 2026-12-14 16:13 |
| 사전 확인 | `manual-test` 이벤트 0건, 최근 알림 0건, `PENDING` 알림 없음 |
| 백업 | `app.jar.before-unanswered`, `~/web-before-u02` |
| jar | 75,805,024바이트. 내 PC와 서버의 SHA-256이 같음 |
| Flyway | 새 마이그레이션 없음 (V3 그대로) |
| 시작 | 로그 "텔레그램 HTTP 클라이언트 (HTTP/1.1, 연결 5초, 발송 10초, polling 35초)", "텔레그램 polling 시작", `Started` 18.7초. ERROR 없음. `/health` UP |
| 새 jar 확인 | 주민 토큰으로 `GET /api/me/home`에 `unanswered_events` 있음, 텔레그램 `LINKED`. 응답 대기 0건일 때 `GET /api/me/events?unanswered=true`도 0건(전체 4건) |
| 주민 웹 | `web/admin/`은 남기고 교체(새 asset `index-DsYz3RUn.js`). 홈 응답 대기 0건, 최근 알림 건수 표시 없음, `/admin/` 정상 |
| 알림 발송 | `manual-test` SUSPECT 5건(5분 재발송 제한을 피하려고 감지 시각을 10·20·30·40·50분 전으로, 5초 간격) 모두 201 → 주민 알림 5건 모두 SENT, attempt 1, 휴대폰에 5건 도착, "N분 전" 표시 |
| 주민·운영자 흐름 | 홈 응답 대기 5건 → 더보기로 미응답 5건만 표시 → 1건에 '실제 의심 상황이에요' 응답 → 운영자 알림 "주민 실제 의심 응답 / 201호 현관 · 16시 40분 감지" → `/admin/?event=` 링크로 그 이벤트 상세 → 홈 응답 대기 4건 |
| 새로고침 | 상세 주소에서 새로고침해도 404 없음 |
| 알림 지연 | `notification`의 `created_at`부터 `sent_at`까지 최소 1초, 최대 2초, 평균 1.2초(5건) |
| 메모리 | app 473.8MiB (상한 768MiB, 61.7%) |
| 정리 | `manual-test` 이벤트 5건과 관련 행 삭제(`operator_verdict` 0, `fp_report` 0, `user_response` 1, `event_view` 2, `notification` 6, `event` 5). 트랜잭션에서 행 수가 같은 것을 보고 COMMIT, 삭제 뒤 `manual-test` 0건 (7.1) |

- 알림 지연은 두 시각이 초 단위라 1초 안팎의 오차가 있고, 휴대폰에 표시되기까지의 시간은 포함하지 않습니다.

### 8.2 다시 배포: BE-22·BE-15(V3)·BE-14 U02 (2026-12-13, main 7a6310a)

| 항목 | 결과 |
|---|---|
| 배포 기준 | main 7a6310a: BE-22 #118, BE-15 #119, BE-14 #120. 앱 jar만 바꿈. 주민 웹은 2026-12-12(8.3), 운영자 웹은 2026-12-11(8.4) 배포 그대로 |
| 테스트 | 706개, 실패·skipped 0 |
| 미리 확인 (2026-12-12) | 로컬 V3 실험에 쓴 jar와 서버 jar의 SHA-256이 같음. 서버 `.env`의 Flyway 설정은 `SPRING_FLYWAY_ENABLED`뿐(나머지는 기본값). RDS 자동 백업 보존 1일, 최근 복원 가능 시간과 시점 복원 화면 확인(실제 복원은 새 DB가 생겨 하지 않음) |
| 배포 전 확인 | 시작 시각 2026-12-12 23:59(자정을 넘겨 진행). MySQL 8.4.11, Flyway V2까지 모두 성공, `CAUTION`·`SUSPECT`가 아닌 `level` 0건, `PENDING` 알림 없음, `manual-test` 이벤트 0건 |
| 백업 | `app.jar.before-be15` |
| jar | 내 PC와 서버의 SHA-256이 같은 것을 보고 다시 시작 |
| Flyway | V3 "notification level check" 적용(0.557초) |
| 시작 | 로그 "텔레그램 HTTP 클라이언트 (HTTP/1.1, 연결 5초, 발송 10초, polling 35초)", "텔레그램 polling 시작", `Started`. `/health` 200 |
| DB | `flyway_schema_history` V3 success, `ck_notification_level` enforced YES, `level`이 빈 주민 알림 0건 |
| 홈 API | 주민 토큰으로 `GET /api/me/home` 정상(다섯 항목). `telegram` 값이 `GET /api/me/telegram`과 같음 |
| 알림 흐름 | SUSPECT 이벤트 → 주민 알림 → 응답 전 `unconfirmed_count` 1 → '실제 의심 상황이에요' 응답 → 운영자 알림 → `unconfirmed_count` 0 |
| 운영자 알림 24시간 기준 (BE-22) | 25시간 전 감지 이벤트의 주민 알림은 `FAILED`("감지 후 24시간 안에 보내지 못함", attempt 0). '실제 의심' 응답 뒤 운영자 알림만 발송되고 감지 시각에 날짜가 붙음 |
| 푸시 | 휴대폰이나 PC에서 텔레그램을 보고 있으면 배너 없이 숫자만 뜸. 앱을 닫고 잠그면 진동과 함께 도착(서버 발송 뒤 약 15초) |
| 정리 | `manual-test` 이벤트 3건과 관련 행 삭제(`user_response` 2, `event_view` 1, `notification` 5) (7.1) |

- 메모리는 이번에 재지 않았습니다.

### 8.3 주민 웹 다시 배포: U07 스위치 (2026-12-12, main ba21d5c)

| 항목 | 결과 |
|---|---|
| 배포 기준 | 주민 웹만 main ba21d5c(#115 포함). 앱 jar는 2026-12-11 배포 그대로(8.4) |
| 백업 | `~/web-before-u07` (6.2) |
| 알림 목록 페이지 넘기기 | 알림이 4건뿐이라 `manual-test` CAUTION 이벤트 20건을 넣어 확인하고 삭제. 스위치가 꺼져 있어 알림은 가지 않음 |
| U07 스위치 | 설정 화면 "주의 알림도 받기". 켜고 새로고침해도 켜짐 유지 |
| 주의 알림 | 켠 상태에서 CAUTION 이벤트 → 텔레그램 주의 알림 도착 |
| 정리 | 확인 뒤 스위치를 끄고 테스트 이벤트 삭제(7.1) |

### 8.4 다시 배포: BE-18·BE-20·BE-21과 주민·운영자 웹 (2026-12-11, main 8b8d357)

| 항목 | 결과 |
|---|---|
| 배포 기준 | main 8b8d357: BE-18 #112, BE-20 #111, BE-21 #114, 운영자 웹 #101과 후속, 주민 웹 #102·#94 |
| 테스트 | 677개, 실패·skipped 0 |
| 백업 | `app.jar.before-be20`, `web` 전체(`~/web-before-fe`) |
| Flyway | 새 마이그레이션 없음 (V2 그대로) |
| 시작 | 로그 "텔레그램 HTTP 클라이언트 (HTTP/1.1, 연결 5초, 발송 10초, polling 35초)", `/health` 200 |
| 로그인 화면 | 목 데이터 버튼 없음 |
| 주민·운영자 흐름 | SUSPECT → 주민 알림 → 링크로 상세 → '실제 의심 상황이에요' 응답 → 운영자 알림 → `/admin/?event=` 링크로 그 이벤트 상세 |
| 발송 로그 | "알림 발송 완료 … attempt=1" 두 건 |
| heartbeat | curl로 204. 실제 워커는 녹화 전 확인(9장) |
| 메모리 | app 437.9MiB (상한 768MiB) |
| 정리 | `app.jar.before-be16` 삭제 |

### 8.5 새벽 배포: U07·BE-16·BE-19 (2026-12-10, main 1110add)

| 항목 | 결과 |
|---|---|
| 배포 기준 | main 1110add: U07 #100, BE-16 #104, BE-19 #109 |
| 테스트 | 642개, 실패·skipped 0 |
| 백업 | `app.jar.before-be16` |
| `.env` | `TELEGRAM_OPERATOR_CHAT_ID` 값을 채우고(6.1) `CLIP_RETENTION_MODE=off` 추가 |
| Flyway | 새 마이그레이션 없음 (V2 그대로) |
| 클립 삭제 | 시작 로그 "클립 보관 만료 정리 모드: OFF" |
| U07 | `GET`·`PATCH /api/me/settings` 동작, 빈 본문 400 |
| 주의 알림 | CAUTION 알림 발송 |
| 운영자 알림 | 주민 `SUSPICIOUS` 응답 → 운영자 알림. 응답을 바꿨다가 다시 `SUSPICIOUS`로 보내도 추가 알림 없음. 링크로 운영자 웹 첫 화면 |
| 메모리 | app 472.5MiB |

- 확인 중 텔레그램 연결이 막혀 약 20분 동안 발송·polling이 실패했습니다. 앱을 다시 시작하자 풀렸고, 재시작 뒤 이미 도착했던 운영자 알림이 한 번 더 갔습니다. 원인은 HTTP/2 연결이 풀에 남는 문제였고 BE-20(#110·#111)에서 고쳤습니다(8.4).

### 8.6 등급 상향 테스트 (2026-12-05, 앱 jar는 2026-12-02 배포 그대로)

| 항목 | 결과 |
|---|---|
| 방법 | 워커 대신 PowerShell로 직접 요청. 모두 기대대로 |
| CAUTION | 201, 알림 없음 |
| 상향 | `PATCH` 200, 알림 1번(SENT). 같은 요청 재시도 200 |
| 막혀야 하는 요청 | LOITERING 상향 400, 내리기 400, 끝난 CAUTION 상향 409 |
| `ended_at` | 같은 값 200, 다른 값 409 |
| 5분 재발송 제한 | 5분 안 새 SUSPECT 201, 알림 행 없음 |
| 메모리 | app 513.6MiB |
| 정리 | `manual-test` 데이터 삭제(7.1) |

### 8.7 BE-13 등급 상향 배포 (2026-12-02, main 00135e3)

| 항목 | 결과 |
|---|---|
| 배포 기준 | main 00135e3 (BE-13 #93, #91까지) |
| 테스트 | 557개, 실패·skipped 0 |
| 백업 | `app.jar.before-be13` |
| DB 백업 | RDS 수동 스냅샷은 학과 IAM 정책이 태그 추가를 막아 실패. 자동 백업(보존 1일)의 시점 복원으로 대신함 |
| Flyway | V1.3 → V2 |
| 알림 level | 기존 주민 알림 행에 level NULL 없음 (V2가 채움) |
| SUSPECT | 201, 알림 1번 ("N분 전" 표시) |
| CAUTION·LOITERING 상향 | 201(알림 없음) → 상향 `PATCH` 200, 알림 1번 → 같은 `PATCH` 다시 200, 추가 알림 없음. 알림 행 SUSPECT·SENT |
| 알림 링크 | 휴대폰 링크로 상세 열람 |
| 정리 | `manual-test` 이벤트 2건과 관련 행 삭제(7.1) |

### 8.8 Must 시연 미팅 (2026-12-01)

| 항목 | 결과 |
|---|---|
| 역할 | 운영자·주민 계정을 휴대폰 두 대로 나눠 확인 |
| 메모리 | app 483.7MiB / 768MiB, 서버 available 1.0GiB, 스왑 0 |

### 8.9 운영자 웹 배포와 1차 통합 (2026-11-20)

| 항목 | 결과 |
|---|---|
| 배포 기준 | 운영자 웹·`nginx.conf`는 main f78195b, 앱 jar는 2026-11-13 배포 그대로(8.10) |
| 운영자 웹 | 새벽에 6.3 순서대로 올림(`web/admin/`에 먼저 올린 뒤 `nginx.conf` 올리고 nginx 다시 시작) |
| `/admin/` | 운영자 로그인 화면 표시. 그때는 이벤트가 없어 목록이 빈 상태 |
| 1차 통합 흐름 | 워커 → 이벤트 수신 → 텔레그램 알림 → 주민 웹 상세·응답·신고 → 운영자 판정까지 막힌 단계 없음 |
| 워커 | 실시간 추론이 아니라 노트북에서 미리 계산한 결과를 재생 (D-14) |
| 오탐 신고·판정 | 주민 오탐 신고 → `/admin/`에서 `operator01`로 판정 → 주민 화면에 판정 결과 반영 |
| 클립 | 워커 클립 업로드 201, 주민 상세 재생 확인 |
| 앱 재시작 | 없음 |
| 메모리 | 재지 못함 (아래) |
| 그 밖 | 같은 날 낮에 인스턴스가 꺼져 있어 다시 켬, 원인은 확인하지 못함(9장) |

- 메모리는 이번에 재지 못했습니다. 다음 시연 때 `docker stats --no-stream`과 `free -h`로 재고, app이 650MiB를 넘으면 `docker-compose.yml`의 메모리 상한을 조정합니다(8.10 기준).

### 8.10 다시 배포 (2026-11-13, main d4a7acc: BE-10·FE-5)

| 항목 | 결과 |
|---|---|
| Flyway | 새 마이그레이션 없음 (V1·V1.1·V1.3 그대로) |
| `.env` | 새 키 없음 |
| 첫 화면 | 프론트 빌드를 `web/`에 올려(6.2) 로그인 화면 표시 |
| 주민 흐름 (휴대폰) | 텔레그램 알림 링크 → 로그인 → U04 상세(열람 기록) → 응답 → 신고 → U03 목록에 반영 |
| 새로고침 | 화면 주소에서 새로고침해도 404 없음 |
| 클립 재생 | 2026-11-14 수동 업로드로 확인(아래). 워커 클립은 리허설 때 확인 |
| 테스트 이벤트 | 확인을 마친 뒤 `manual-test` 이벤트 삭제(7.1) |

메모리 (텔레그램 켜짐, 요청 후)

| 항목 | 값 |
|---|---|
| 서버 used / available (`free -h`) | 923MiB / 982MiB (전체 1.9GiB) |
| 스왑 | 64KiB 사용 (2GiB, 5.2에서 만듦) |
| app 컨테이너 | 442MiB (상한 768MiB, 57.5%) |
| nginx 컨테이너 | 4MiB |

- 서버 전체는 약 1GiB 여유가 있고, 먼저 걸리는 것은 app 컨테이너 상한(768MiB)입니다. 리허설 중 `docker stats`로 보고 650MiB를 넘으면 `docker-compose.yml` 상한을 1GiB로 올립니다.
- 클립 확인 (2026-11-14): 15초 720p H.264 mp4(약 10MB) 업로드 201, 휴대폰 U04에서 재생. 업로드 뒤 app 426MiB/768MiB, 서버 used 855MiB·available 1.0GiB, 스왑 0. 확인한 이벤트와 S3 클립은 7.1 방법으로 지움.

### 8.11 실제 백엔드 1차 배포 (2026-11-11, main 기준)

| 항목 | 결과 |
|---|---|
| `/health` | `{"status":"UP"}` |
| 로그인 | 운영자·주민 계정 모두 성공 (시드 비밀번호 변경 뒤) |
| Flyway | V1·V1.1·V1.3 적용, 샘플 시드 없음 (프로필 없이 실행) |
| DB 시각 | 시드 행 `created_at`이 한국 시간 |
| 재부팅 | 인스턴스를 다시 켠 뒤 app·nginx 자동 기동 |
| 텔레그램 polling | 시연용 봇으로 "텔레그램 polling 시작" 로그 확인 |
| 텔레그램 연결 | `resident201`로 `POST /api/me/telegram` → 휴대폰에서 시작 → `GET`의 `status` `LINKED` |
| 알림 발송 | 워커 키로 수동 이벤트 1건(`zone-201-door`, `model_version` `manual-test`) → 휴대폰에 "침입 의심 감지", "N분 전"이 발송 시각 기준으로 맞게 표시 |
| 알림 링크 | 프론트 빌드 전이라 선배포용 페이지가 열리고 401로 "DB 연결에 문제"가 보임 (4장 `web/index.html`과 같은 이유) |

- 위 테스트 이벤트는 배포 DB에 남아 있어 `resident201`의 이벤트 목록(U03)에 보입니다. (2026-11-13 삭제, 8.10)

메모리 (실제 백엔드, 요청 없는 상태, 텔레그램 꺼짐)

| 항목 | 값 |
|---|---|
| 서버 used / available (`free -h`) | 890MiB / 1.0GiB (전체 1.9GiB) |
| 스왑 | 4KiB 사용 (2GiB, 5.2에서 만듦) |
| app 컨테이너 | 417MiB (상한 768MiB, 54%) |
| nginx 컨테이너 | 8MiB |

- app이 650MiB를 넘으면 `docker-compose.yml`의 메모리 상한을 1GiB로 올리는 것을 검토합니다.

### 8.12 선배포 확인 기록 (2026-10-30)

| 항목 | 결과 |
|---|---|
| 휴대폰(LTE)·노트북 브라우저 접속 | 정상, "서버와 DB 모두 정상이에요." 표시 |
| `/api/health` | `db: UP`, MySQL 8.4.x |
| RDS | EC2에서 접속, `villa_guard` 생성 |
| S3 | 역할로 ls·업로드·삭제 성공 |
| 바깥 HTTPS | `api.telegram.org` 302 (연결 정상) |
| 컨테이너 | app·nginx 모두 Up |
| DB 세션 시간대 (10/31) | `/api/health`의 db_time_zone `Asia/Seoul`, db_time 한국 시간 (스모크 앱) |
| JVM·nginx (10/31) | 컨테이너 시간 KST, JAVA_OPTS `-Duser.timezone=Asia/Seoul`, `/health`가 앱으로 전달됨 |

메모리 (스모크 앱, 요청 없는 상태)

| 항목 | 값 |
|---|---|
| 전체 / 사용 / 사용 가능 | 1.9GiB / 688MiB / 1.2GiB |
| 스왑 | 2.0GiB 중 64KiB 사용 |
| app 컨테이너 | 168MiB (상한 768MiB, 21.9%) |
| nginx 컨테이너 | 4MiB |

프로세스별 RSS: java 약 190MB · dockerd 약 100MB · containerd 약 49MB · snapd 약 40MB · amazon-ssm-agent 약 51MB(2개) · 기타 Ubuntu 기본 서비스 각 20~27MB. OS와 Docker 기본 사용량이 약 500MB이고 앱은 약 200MB입니다.

해석과 한계
- 스모크 앱 기준으로는 여유가 있습니다.
- 실제 백엔드(JPA, 보안, 텔레그램 롱 폴링, Outbox 스케줄러, S3 SDK)는 더 쓸 것으로 예상되며 요청이 몰리는 상황은 재지 않았습니다. **BE-3 코드를 올린 뒤 같은 방법으로 다시 측정**합니다.
- 영상은 배포에서 S3 서명 URL로 브라우저가 직접 받게 해 EC2 부담을 줄입니다.
- t3.small은 기준 CPU 사용률을 넘으면 크레딧을 소모하므로 오래 바쁜 상황에서는 CPU도 함께 봅니다.

## 9. 남은 일

- [x] EIP 연결 (학과)
- [x] 443 개방 여부 확인 → 열리면 무료 도메인 + Let's Encrypt로 HTTPS (D-14): 443 개방 여부를 확인하지 못해 HTTP로 시연함(한계)
- [x] EC2 자동 중지 규칙과 시연일 운영 방법 확인 (학과)
- [x] BE-3 jar로 교체 후 메모리 재측정, 로그인까지 동작 확인 (최종 완료 기준)
- [x] 자동 배포 (GitHub Actions + SSH 또는 self-hosted runner, 이미지는 GHCR): 하지 않기로 함. 수동 배포(6장)
- [x] 컨테이너를 root가 아닌 사용자로 실행: 하지 않음(한계)
- [x] BE 기능 배포 전에 `villa_guard`에만 권한이 있는 앱 전용 DB 계정을 만들어 `DB_USER`를 교체 (권한 범위는 스키마 생성 방식에 맞춰 BE-3·BE-7과 정함)
- [x] BE-3 jar 배포 때 `.env`에 `JWT_SECRET`, `WORKER_API_KEY` 추가 (`.env.example`은 BE-3 PR에서 추가)
- [x] 새 PC에서 로컬 실행 한 번에 성공하는 절차 (완료 기준, #24): 다른 팀원 확인은 하지 못함(한계)
- [x] 첫 배포 때 스키마(V1)와 기본 시드(V1.1)를 함께 적용 (V2 이후에 1.1을 넣으면 Flyway 검증 실패)
- [x] 첫 배포 직후 시드 계정 비밀번호를 UPDATE로 바꾸고 token_version 올리기 (새 해시는 레포에 두지 않음, 바꾸기 전에는 서버 주소 공유하지 않기)
- [x] RDS에 villa_app 계정 생성(villa_guard.* 전체 권한)하고 DB_USER 교체
- [x] 프론트 빌드(FE-5)를 `web/`에 올려 선배포용 index.html 교체
- [x] BE-10(U04·응답·신고)·FE-5 머지 뒤 다시 배포, 텔레그램 켠 상태로 메모리 재측정
- [x] 필요하면 `/api/operator/export`에만 `proxy_buffering off`: 하지 않음(한계)
- [x] 리허설 때 워커 클립 업로드 201·재생 확인 (앱 경로는 2026-11-14 수동 업로드로 확인(8.10), 워커 업로드는 2026-11-20 1차 통합에서 확인(8.9))
- [x] 운영자 웹(#87) 배포 뒤 `/admin/`에서 `operator01` 로그인·판정 확인
- [x] 다음 시연 때 `docker stats --no-stream`·`free -h`로 메모리 재측정 (app 650MiB 넘으면 `docker-compose.yml` 상한 1GiB로, 8.10·8.11). 2026-12-01~12-14에 다섯 번 재서 모두 650MiB 아래(8.8·8.6·8.5·8.4·8.1)
- [x] 최종 발표는 녹화 영상으로 하기로 해서 자동 정지 예외는 신청하지 않음. 서버가 필요한 날 켜고 `/health` 확인 (D-14)
- [x] 녹화 전 실제 워커로 heartbeat 204·`cam-01` `last_heartbeat_at` 갱신 확인 (8.4). 2026-12-15 녹화 중 실제 워커 heartbeat 7번 모두 204, `cam-01` `worker_version` `manual-test` → `0.1.0`
- [x] 2026-11-20 낮 인스턴스 정지 원인 확인: 학과 계정에 CloudTrail 조회 권한이 없어 확인하지 못함(2026-12-15). 꺼지면 콘솔에서 인스턴스 시작
- [x] 녹화 때 휴대폰·PC에서 텔레그램을 닫아 두고 잠금 화면 푸시 확인 (8.2). 2026-12-15 녹화에서 확인
