-- =====================================================================
-- notification.level: 알림 작업을 만든 때의 등급 (BE-13 등급 상향, tables.md 3.13)
-- 적용: local·테스트·배포 모두 (db/migration)
--
-- 왜 필요한가
--  - CAUTION → SUSPECT 상향이 생기면 같은 이벤트에 CAUTION 알림과 SUSPECT 알림이 함께 있을 수 있음
--  - 5분 재발송 제한(D-10)은 이벤트의 지금 등급이 아니라 알림을 만든 때의 등급으로 비교해야 함
--    (이벤트 등급으로 비교하면 상향된 이벤트의 CAUTION 알림이 비교 대상에서 빠짐)
--  - 알림 제목도 이 등급으로 정함 (CAUTION 알림이 상향 뒤에 늦게 나가도 '주의 상황 감지')
--
-- 이 파일은 열 추가(NULL 허용)와 기존 행 채우기만 함. CHECK(RESIDENT_INTRUSION이면 필수, CAUTION·SUSPECT만)는 V3에서
--  - V3 전까지는 이 열을 모르는 이전 버전 앱으로 되돌려도 알림 INSERT가 실패하지 않게 하기 위함
--  - 되돌린 동안 생긴 행은 level이 NULL이라 V3에서 같은 UPDATE를 한 번 더 한 뒤 CHECK를 건다
--
-- 기존 행 채우기: 이 버전 전에는 등급 상향이 없어서(PATCH 상향은 400) 알림을 만든 때의 등급 = 지금 이벤트 등급
-- 다른 type(운영자 알림)은 등급이 없으므로 NULL 그대로 둠
-- =====================================================================

ALTER TABLE notification
    ADD COLUMN level VARCHAR(10) NULL AFTER type;

UPDATE notification n
JOIN event e ON e.id = n.event_id
SET n.level = e.level
WHERE n.type = 'RESIDENT_INTRUSION'
  AND n.level IS NULL;
