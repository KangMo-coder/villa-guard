-- =====================================================================
-- notification.level CHECK (BE-15, tables.md 3.13)
-- 적용: local·테스트·배포 모두 (db/migration)
--
-- RESIDENT_INTRUSION이면 level 필수, 값은 CAUTION·SUSPECT만. 운영자 알림(다른 type)은 등급이 없으므로 NULL 허용
--
-- 순서
--  1. 빈 level 채우기: V2 뒤에 level을 모르는 이전 버전 앱으로 되돌린 동안 만든 행이 남아 있으면 CHECK를 걸 때 실패하므로
--     V2와 같은 UPDATE를 한 번 더 함. 이벤트는 ck_notification_target·FK로 항상 있고 event.level은 NOT NULL이라 모두 채워짐
--  2. CHECK 추가. CHECK는 결과가 NULL이면 통과하므로 IS NOT NULL을 따로 검사함 (tables.md 1장)
--
-- 이 파일을 적용한 뒤에는 level을 넣지 않는 앱(V2를 모르는 버전)으로 되돌리면 주민 알림 INSERT가 실패함 (backend/README 스키마 변경)
-- =====================================================================

UPDATE notification n
JOIN event e ON e.id = n.event_id
SET n.level = e.level
WHERE n.type = 'RESIDENT_INTRUSION'
  AND n.level IS NULL;

ALTER TABLE notification
    ADD CONSTRAINT ck_notification_level CHECK (
        (level IS NULL OR level IN ('CAUTION', 'SUSPECT'))
        AND (type <> 'RESIDENT_INTRUSION' OR level IS NOT NULL)
    );
