# 문앞지킴 주민용 모바일 웹 · FE-3

이창현 담당인 로그인(U01), 이벤트 목록(U03)·상세(U04), 상황 응답, 오탐 신고(U05)·접수 완료(U06)를 구현합니다. React·JavaScript·Vite와 React Router를 사용하며 화면 기준 폭은 **360~430px**, 최대 폭은 430px입니다.

화면과 앱 전용 스타일은 CSS Modules를 사용합니다. 해당 JSX 옆의 `*.module.css`, 재사용 스타일은 `common.module.css`와 `Button.module.css`, 앱 레이아웃은 `App.module.css`에서 관리합니다. `components/ui/`에는 shadcn/ui의 구성 방식을 바탕으로 조정한 JavaScript Button·Input·Textarea·Card·Badge를 두고, 부품 내부에서만 Tailwind 클래스를 사용합니다.

회색 팔레트와 테마 변수는 `shadcn.css`, 글꼴·기본 초기화·접근성 기본값은 `global.css`에서 관리합니다. Tailwind CSS 3.4와 PostCSS를 Vite에서 연결하고 `corePlugins.preflight: false`로 전체 화면에 대한 Preflight 초기화를 비활성화했습니다. 네트워크 제한으로 로컬 캐시에 있는 버전을 설치했으며, 클래스 조합·버튼 변형·`asChild` 처리는 `lib/`와 UI 부품의 로컬 구현을 사용합니다. shadcn CLI로 생성한 원본과는 차이가 있습니다.

작업 기준과 UI/UX 반영·검증 기록은 작업 루트의 `docs/villa-guard-front-UIUX-작업-기준.md`에서 확인할 수 있습니다. 주민용 5개 화면의 카드·간격·처리 상태 표시를 정리한 1차안이 반영되어 있습니다. Dribbble 원본 대조와 실제 브라우저 확인은 아직 완료하지 않았으며, 자세한 변경·검증 범위는 해당 문서 10절에 기록했습니다.

```bash
npm install
npm run dev
```

개발 서버 주소에서 `예시 데이터로 둘러보기`를 누르면 서버 없이 흐름을 확인할 수 있습니다. 데모는 화면에 항상 표시되며 데이터는 현재 브라우저 탭의 `sessionStorage`에만 저장됩니다. 실제 신고·알림은 전송하지 않습니다. 실제 로그인 실패나 API 오류가 데모 모드로 자동 전환되지 않습니다.

실제 서버를 사용할 때는 `.env.example`을 `.env.local`로 복사하고 `API_PROXY_TARGET`을 설정합니다. 기본값은 `http://localhost:8080`입니다. 개발 서버가 `/api` 요청을 전달합니다. API 준비 상태는 저장소 코드와 확인해야 하며, 명세를 따른 호출 코드를 작성한 것이 서버 연동 검증 완료를 뜻하지 않습니다.

배포 시 `/api`를 백엔드로 전달하고 나머지 화면 경로를 `index.html`로 연결해야 합니다. 별도 API origin을 쓰려면 `VITE_API_BASE_URL`과 서버 CORS 설정이 필요합니다. 텔레그램 알림 경로 `/events/{event_id}`의 직접 접근·새로고침도 SPA fallback이 필요합니다. 운영자 연락처가 확정되면 `VITE_OPERATOR_PHONE`을 지정합니다.

```bash
npm run lint
npm test
npm run build
```

자동 검사는 인증 헤더·401 처리·API 오류, KST 쿼리 인코딩, 열람/응답 구분, 신고와 NORMAL 응답 동시 저장, 중복 신고·응답 잠금 등을 확인합니다. 브라우저에서 360·390·430px의 줄바꿈·터치·키보드 포커스와 실제 서버 연동은 별도로 확인해야 합니다.

화면 주소는 `/login`, `/events`, `/events/{event_id}`, `/events/{event_id}/report`, `/events/{event_id}/report/complete`입니다. 인증이 필요한 이벤트로 접근하면 로그인 뒤 해당 이벤트를 다시 조회합니다. 토큰은 탭 단위 `sessionStorage`에 저장하고 로그아웃·보호된 API의 401에서 삭제합니다.

기준 문서는 작업 루트의 `docs/화면 목록 및 사용자 흐름 정의 v0.7.md`, `docs/villa-guard-front-UIUX-작업-기준.md`와 `villa-guard/docs/openapi.yaml`입니다. U07 텔레그램 설정과 운영자 화면은 이번 FE-3 범위에 포함하지 않습니다.


## 데모 데이터 초기화

현재 앱을 연 탭의 개발자 도구 Console에서 아래 코드를 실행하면 데모의 열람·응답·신고 변경 기록을 초기 예시 데이터로 되돌립니다. 로그인은 유지하며 실제 서버 데이터는 변경하지 않습니다.

```js
sessionStorage.removeItem('villa-guard-demo-events');
window.location.assign('/events');
```

초기 예시에는 검토 완료 신고가 있는 이벤트도 포함되어 있습니다. 신고 흐름은 목록의 첫 번째 미신고 이벤트로 다시 확인합니다. 새로고침이나 로그아웃만으로는 데모 이벤트 기록을 초기화하지 않습니다.
