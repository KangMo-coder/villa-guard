-- =====================================================================
-- cam-01 감시영역을 시연 영상(COM-5 P1, 1920x1080) 구도에 맞춤 (1차 통합 COM-6 준비)
-- 적용: local·테스트·배포 모두 (V1.1 기본 시드와 같은 db/seed-base)
--
-- 왜 바꾸나 (11/7 강원모 요청, AI-7 #75)
--  - V1.1의 cam-01 좌표는 contracts 3.4 예시 값이라 P1 영상에서는 도어락이 영역 밖에 있음
--  - 워커는 영역·도어락 위치를 GET /api/cameras/{camera_id}/config로 받아 쓰므로 시드가 영상과 맞아야 감지됨
--  - 값은 #75 inference/config/com5-P1.json과 같음: 영역 화면 전체, 도어락 (0.34, 0.38)
--
-- 공동현관 영역을 cam-02로 옮기는 이유
--  - 워커는 사람 발 위치가 들어간 영역이 여러 개면 면적이 작은 영역을 고름(contracts 3.4)
--  - cam-01이 화면 전체가 되면 공동현관(x 0.05~0.35)이 더 작고 도어락 x 0.34도 그 안이라,
--    문 앞 사람이 공용 영역으로 잡혀 주민 알림이 나가지 않음
--  - 삭제는 샘플 이벤트(local, e...010)가 FK로 참조해서 못 함. 좌표는 그대로 두며 cam-02의 202호 영역과 겹치지 않음
--  - 이미 있는 이벤트의 camera_id는 바꾸지 않음(그 시점의 기록). 영역을 바꾸면 지난 이벤트도 바뀐 기준으로 보이는
--    것은 backend/README '운영자 API (BE-8)'의 MVP 한계와 같음
--
-- 시연 영상이 바뀌면: 좌표만 바꿀 때는 A06 수정 API(PUT /api/operator/zones/{zone_id}, 운영자)로 바꾸거나 새 마이그레이션
-- 버전: V2는 BE-4 후속(서호진)이 쓰기로 해서 그보다 작은 1.3. V2보다 먼저 배포돼야 함(나중에 오면 순서가 어긋나 기동 실패)
-- =====================================================================

UPDATE zone
SET rect_x = 0.0000, rect_y = 0.0000, rect_width = 1.0000, rect_height = 1.0000,
    door_lock_x = 0.3400, door_lock_y = 0.3800
WHERE id = 'zone-201-door';

UPDATE zone
SET camera_id = 'cam-02'
WHERE id = 'zone-common-entrance';

-- 워커가 5분마다 updated_at을 비교해 설정을 다시 읽도록 올림 (Camera.touchConfig와 같은 규칙: 지금, 같거나 이르면 이전 값 + 1초)
-- 세션 시간대는 JDBC 옵션으로 Asia/Seoul이라 NOW()는 한국 시간 (tables.md 1장)
UPDATE camera
SET config_updated_at = GREATEST(NOW(), config_updated_at + INTERVAL 1 SECOND)
WHERE id IN ('cam-01', 'cam-02');
