# 배포 가이드 (BE-5)

> 상태: 선배포 1차 완료 (2026-10-30). 최종 배포(로그인까지 동작)는 BE-3 이후에 이 문서를 갱신합니다.
> 이 문서에는 IP, RDS 엔드포인트, 버킷 이름, 계정 ID, IAM 사용자 이름, 비밀번호를 적지 않습니다. `<서버 IP>`처럼 자리만 표시합니다.

## 1. 목적과 범위

- 선배포의 목적은 실제 기능을 올리기 전에 **학과 AWS에서 배포 경로가 끝까지 이어지는지** 확인하는 것입니다.
- 확인 항목
    1. 휴대폰 브라우저(LTE)에서 `http://<서버 IP>` 접속
    2. Spring 앱에서 RDS MySQL 연결
    3. 액세스 키 없이 EC2 역할(인스턴스 프로파일)로 S3 읽기·쓰기
    4. 서버에서 바깥 HTTPS 연결(텔레그램 API)
    5. 메모리 사용량
- BE-3 코드가 아직 없어서 `infra/smoke/`의 최소 Spring 앱(스모크 앱)으로 확인했습니다. BE-3 코드가 main에 들어오면 jar만 바꿔 같은 배포 설정을 씁니다.

## 2. 구성

```
브라우저 ──HTTP 80──▶ [EC2]
                      ├─ nginx 컨테이너 (80)
                      │    ├─ /api/*  ──▶ app 컨테이너 (8080, 외부 비공개)
                      │    └─ 그 외   ──▶ 정적 파일 (web/index.html, 이후 FE 빌드 결과)
                      └─ app 컨테이너 (Spring Boot, Java 21)
                           ├─ JDBC 3306 ──▶ RDS MySQL 8.4 (EC2 보안 그룹에서만 허용)
                           └─ 인스턴스 프로파일 ──▶ S3 (퍼블릭 차단)
```

- FE도 같은 Nginx에서 서빙합니다(같은 출처라 CORS가 필요 없고 HTTPS 페이지에서 HTTP API를 부르는 혼합 콘텐츠 문제도 없습니다).
- 시연은 HTTP 기준입니다. Route53·ACM은 쓸 수 없고 443 개방 여부는 학과 확인 중입니다(결정 문서 D-14).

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
- RDS 생성 시 스토리지를 gp3로 하면 권한 오류가 났고 gp2로 생성됐습니다.
- EC2가 매일 새벽 2시(KST)쯤 자동으로 중지되는 것으로 보였습니다(상태 전환 사유 `User initiated`, 02:00:20 KST). 학과 확인해보겠습니다.
- EIP는 학과가 인스턴스 ID를 받아 연결합니다. 연결 전에는 인스턴스를 다시 켤 때마다 퍼블릭 IP가 바뀝니다.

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
| `Dockerfile` | `eclipse-temurin:21-jre`에 `app.jar`를 넣어 실행합니다. `TZ=Asia/Seoul`, `JAVA_OPTS="-Xms128m -Xmx512m"` |
| `docker-compose.yml` | `app`(내부 8080만 노출, `.env` 읽음, 메모리 상한 768MiB)과 `nginx`(80 공개). 둘 다 `restart: unless-stopped`라 인스턴스를 다시 켜면 자동으로 뜹니다 |
| `nginx.conf` | `/api/`와 `/health`는 `app:8080`으로 프록시, 나머지는 `web/` 정적 파일. 업로드 상한 60MB(클립 50MB보다 크게 두어 초과 요청을 Spring이 계약대로 413으로 응답) |
| `web/index.html` | 접속하면 `/api/health`를 불러 "서버와 DB 모두 정상이에요." 또는 실패 원인을 보여 줍니다 |
| `.env.example` | `DB_URL=jdbc:mysql://<RDS 엔드포인트>:3306/villa_guard?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8`, `DB_USER`, `DB_PASSWORD` 자리 |

`.gitignore`(레포 루트)에 `infra/deploy/.env`, `infra/deploy/app.jar`, `*.pem`을 추가했습니다. 루트 `.gitignore`의 `.env`·`!.env.example` 규칙과 `infra/smoke/.gitignore`의 `build/` 규칙도 함께 적용됩니다.

## 5. 처음 배포하는 절차

### 5.1 로컬 (Windows PowerShell)

```powershell
# jar 빌드 (infra/smoke에서)
./gradlew bootJar
copy build\libs\smoke-0.0.1-SNAPSHOT.jar ..\deploy\app.jar   # -plain이 안 붙은 jar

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

### 5.4 앱 올리기

로컬 PowerShell에서 (서버에 `~/villa-guard`를 미리 만들지 않습니다)

```powershell
scp -i ~/.ssh/villa-guard-key.pem -r D:\dev\villa-guard\infra\deploy ubuntu@<서버 IP>:~/villa-guard
```

서버에서

```bash
cd ~/villa-guard
cp .env.example .env
nano .env            # <RDS 엔드포인트>, <마스터 비밀번호>를 실제 값으로 (꺾쇠까지 지움)
chmod 600 .env
docker compose up -d --build
docker compose ps    # app, nginx 모두 Up
```

### 5.5 확인

```bash
curl -s localhost/api/health     # "db":"UP", "db_version":"8.4.x", "db_time_zone":"Asia/Seoul", db_time이 한국 시간
free -h
docker stats --no-stream
```
앱 연결의 DB 시간대는 `/api/health`의 `db_time`·`db_time_zone`으로 확인합니다(앱 연결에서 `SELECT NOW(), @@session.time_zone`을 실행한 값). `DB_URL`의 `connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true`가 세션 시간대를 맞추며 이 옵션이 없으면 RDS 기본값(UTC)이라 `DEFAULT CURRENT_TIMESTAMP` 컬럼이 9시간 어긋납니다(tables.md 1장). mysql 클라이언트로 직접 접속하면 UTC가 나오는 것이 정상입니다.

브라우저와 휴대폰(LTE)에서 `http://<서버 IP>` 접속 → "서버와 DB 모두 정상이에요."

## 6. 다시 배포 (jar만 바꿀 때)

```powershell
./gradlew bootJar
copy build\libs\<jar 이름>.jar ..\deploy\app.jar
scp -i ~/.ssh/villa-guard-key.pem D:\dev\villa-guard\infra\deploy\app.jar ubuntu@<서버 IP>:~/villa-guard/
```

```bash
cd ~/villa-guard
docker compose up -d --build app
docker compose logs -f app       # 오류 없는지 보고 Ctrl+C
```

## 7. 운영 메모

| 상황 | 방법 |
|---|---|
| 인스턴스 켜기·끄기 | EC2 → 인스턴스 ID → 오른쪽 위 **인스턴스 상태** → 시작·중지. 주황색 "인스턴스 시작" 버튼은 새 인스턴스 생성이라 누르지 않음. "인스턴스 종료"는 삭제 |
| 다시 켠 뒤 | 컨테이너는 자동으로 뜸. IP가 바뀌므로 새 IP로 접속(EIP 연결 전까지) |
| 로그 | `docker compose logs -f app`, `docker compose logs nginx` |
| 다른 장소에서 SSH | 22번은 배포 담당자 IP만 허용. 필요하면 SSH 전용 보안 그룹을 새로 만들어 EC2에 추가 |
| RDS 직접 접속 | 노트북에서는 안 됨(EC2에서만 허용). 필요하면 EC2를 거치는 SSH 터널 사용 |

문제 해결

| 증상 | 확인 |
|---|---|
| SSH `Connection timed out` | 현재 IP가 보안 그룹 22번 규칙과 같은지 |
| SSH `UNPROTECTED PRIVATE KEY FILE` | 5.1의 `icacls` 두 줄 다시 실행 |
| `"db":"DOWN"` | `docker compose logs app`, `.env`의 엔드포인트·비밀번호·DB 이름, RDS 보안 그룹 |
| 502 Bad Gateway | 앱 기동 중일 수 있음. 30초 뒤 다시, 계속되면 `docker compose logs app` |
| 브라우저 접속 안 됨 | 서버에서 `curl localhost`가 되는지, 주소가 `http://`인지 |
| S3 `AccessDenied` | 인스턴스 프로파일 연결 여부, 버킷 이름 |

## 8. 선배포 확인 기록 (2026-10-30)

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

- [ ] EIP 연결 (학과)
- [ ] 443 개방 여부 확인 → 열리면 무료 도메인 + Let's Encrypt로 HTTPS (D-14)
- [ ] EC2 자동 중지 규칙과 시연일 운영 방법 확인 (학과)
- [ ] BE-3 jar로 교체 후 메모리 재측정, 로그인까지 동작 확인 (최종 완료 기준)
- [ ] 자동 배포 (GitHub Actions + SSH 또는 self-hosted runner, 이미지는 GHCR)
- [ ] 컨테이너를 root가 아닌 사용자로 실행
- [ ] BE 기능 배포 전에 `villa_guard`에만 권한이 있는 앱 전용 DB 계정을 만들어 `DB_USER`를 교체 (권한 범위는 스키마 생성 방식에 맞춰 BE-3·BE-7과 정함)
- [ ] BE-3 jar 배포 때 `.env`에 `JWT_SECRET`, `WORKER_API_KEY` 추가 (`.env.example`은 BE-3 PR에서 추가)
- [ ] 새 PC에서 로컬 실행 한 번에 성공하는 절차 (완료 기준)
- [ ] 첫 배포 때 스키마(V1)와 기본 시드(V1.1)를 함께 적용 (V2 이후에 1.1을 넣으면 Flyway 검증 실패)
- [ ] 첫 배포 직후 시드 계정 비밀번호를 UPDATE로 바꾸고 token_version 올리기 (새 해시는 레포에 두지 않음, 바꾸기 전에는 서버 주소 공유하지 않기)
- [ ] RDS에 villa_app 계정 생성(villa_guard.* 전체 권한)하고 DB_USER 교체