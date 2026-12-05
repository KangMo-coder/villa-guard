# 문앞지킴 주민용 모바일 웹

React·Vite로 만든 주민용 웹입니다. 로그인 후 알림 목록과 이벤트 상세를 확인하고, 상황 응답·오탐 신고와 텔레그램 알림 연결을 이용할 수 있습니다.

## 실행

Node.js 22 이상에서 실행합니다.

```bash
cd frontend/user
npm ci
npm run dev
```

개발 서버는 기본적으로 `/api` 요청을 `http://localhost:8080`의 Spring Boot 서버로 전달합니다. 주소를 바꾸려면 `.env.example`을 `.env.local`로 복사해 `API_PROXY_TARGET`을 설정하세요.

목 데이터 모드는 기본값이 꺼짐입니다. `.env.local`에 `VITE_ENABLE_DEMO=true`를 설정하고 개발 서버를 재시작하거나 새로 빌드한 뒤, 로그인 화면에서 **목 데이터로 둘러보기**를 선택하면 활성화됩니다. 이용 중 화면 상단에 **목 데이터 모드**가 표시되며 실제 신고나 알림을 전송하지 않습니다. 실제 API 호출이 실패하면 오류가 표시됩니다. 배포 환경과 Must 점검에서는 `VITE_ENABLE_DEMO`를 비워 두거나 `false`로 설정하세요.

## 주민 API와 알림 링크

- 목록의 `viewed`는 개인 열람, `confirmed`와 `response`는 세대 응답 상태를 표시합니다.
- 목록에서 감지 행동은 `SUSPECT`와 `INTRUSION_ATTEMPT` 조합일 때만 생략합니다. 날짜 필터는 한국 시간으로 시작일부터 종료일까지 포함해 조회합니다.
- 신고가 이미 접수됐거나 응답이 잠긴 경우 상세를 다시 조회합니다. 정상 응답은 신고 제출 시 저장됩니다.
- 텔레그램 알림의 `/events/{event_id}` 링크는 미로그인 또는 세션 만료 상태에서 로그인 후 해당 이벤트로 돌아갑니다. 이전 `/#event={event_id}` 형식도 지원합니다.
- 실제 인증과 예시 데이터는 현재 탭의 `sessionStorage`에 보관합니다. 텔레그램과 일반 브라우저의 저장소가 다르면 다시 로그인해야 합니다.

## 텔레그램 연결

로그인 후 내 정보 메뉴의 텔레그램 알림 설정에서 연결·상태 확인·취소·해제를 할 수 있습니다. 연결 대기 중에는 5초마다 상태를 확인하며 새 링크를 발급하면 이전 링크는 무효가 됩니다. 예시 데이터 모드에서는 실제 봇을 연결하지 않습니다.

실제 연결에는 백엔드의 `TELEGRAM_BOT_TOKEN`과 `TELEGRAM_BOT_USERNAME`이 필요합니다. 알림 링크의 `FRONT_URL`은 사용자가 접속할 수 있는 프론트엔드 주소여야 합니다.

## 검사

```bash
npm run lint
npm test
npm run build
```

실제 API 확인은 `.env.local`에 `VILLA_API_TOKEN` 또는 `VILLA_LOGIN_ID`와 `VILLA_LOGIN_PASSWORD`를 설정한 뒤 실행합니다. 상세 검사는 이벤트 열람 기록을 남깁니다.

```bash
npm run check:api
npm run check:api -- --detail
```

`VILLA_EVENT_ID`를 지정하면 해당 이벤트의 상세를 검사합니다. 검사 스크립트는 응답이나 신고를 제출하지 않습니다.

## 배포

`/api`는 백엔드에 전달하고 나머지 경로는 `index.html`로 연결해야 이벤트 링크 직접 진입과 새로고침이 동작합니다. 통합 배포 구성은 저장소의 `docs/deploy.md`를 참고하세요. 운영자 전화번호는 `VITE_OPERATOR_PHONE`으로 설정합니다.
