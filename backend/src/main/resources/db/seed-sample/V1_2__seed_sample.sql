-- =====================================================================
-- villa-guard 샘플 시드 (BE-7) — 이벤트·열람·응답·신고·판정
-- 적용: local·테스트만 (spring.flyway.locations에 classpath:db/seed-sample). 배포에는 넣지 않음
--       → 시연 DB에 파일 없는 클립·대기 중인 신고가 섞이지 않게 (#61 리뷰, 서호진)
-- 기본 시드(db/seed-base/V1_1__seed_base.sql)의 계정·카메라·영역을 참조함
--
-- 목적: FE(이창현)가 이 데이터로 U03·U04·A07·A08 등 화면을 확인
-- 시각: NOW() 기준 상대값이라 적용한 날짜 기준으로 '최근' 이벤트가 됨
--       NOW()는 세션 시간대(Asia/Seoul, JDBC 옵션)를 따름 (tables.md 1장)
-- 주의: Flyway가 한 번 적용한 뒤에는 이 파일을 고치지 않음 (체크섬 오류로 기동 실패)
--       로컬 DB에 이미 적용했다면: docker compose down -v → up -d → 앱 다시 기동
-- =====================================================================

-- ---------------------------------------------------------------------
-- 카메라 수신 상태: cam-01은 '연결됨', cam-02는 heartbeat 없음 → '미연결' 표시 확인용 (D-10)
-- ---------------------------------------------------------------------
UPDATE camera
SET last_heartbeat_at = NOW() - INTERVAL 30 SECOND,
    last_frame_at     = NOW() - INTERVAL 31 SECOND,
    last_fps          = 15.00,
    worker_version    = 'seed'
WHERE id = 'cam-01';

-- ---------------------------------------------------------------------
-- 이벤트 10개 (CAUTION 3, SUSPECT 7). id는 고정 UUID v4 → 알림 링크 /events/{id} 진입 확인에 사용
-- 주의(CAUTION) 이벤트는 contracts 4장 기본 등급에 맞춰 LOITERING(문 앞 서성거림)으로 둠
--
--  #   세대·영역            등급     행동               상태   클립       주민 응답·신고·판정
--  01  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      미열람
--  02  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      SUSPICIOUS
--  03  201 zone-201-door   CAUTION  LOITERING          ENDED  PREPARING  UNSURE
--  04  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      NORMAL + 신고 PENDING (판정 대기, A08)
--  05  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      UNSURE → NORMAL + 신고 REVIEWED + 판정 FALSE_POSITIVE
--  06  201 zone-201-door   CAUTION  LOITERING          OPEN   PREPARING  미열람 (감지 중)
--  07  202 zone-202-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      SUSPICIOUS + 판정 TRUE_POSITIVE (신고 없음), 운영자 확인
--  08  202 zone-202-door   CAUTION  LOITERING          ENDED  PREPARING  미열람
--  09  202 zone-202-back   SUSPECT  DOOR_TAMPERING     ENDED  EXPIRED    UNSURE (40일 전, 클립 30일 보관 만료 D-11)
--  10  공용 zone-common-*   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      운영자만 (D-04), 운영자 확인
--
-- 클립: READY는 clip_key가 있지만 실제 파일은 없음 (저장·재생 URL은 BE-9) → 재생 실패 화면이 나올 수 있음
-- ---------------------------------------------------------------------
INSERT INTO event (id, camera_id, zone_id, level, action, status, started_at, ended_at, received_at,
                   confidence, model_version,
                   clip_key, clip_started_at, clip_ended_at, clip_size_bytes, clip_uploaded_at, clip_deleted_at,
                   operator_checked_at, operator_checked_by) VALUES
    ('e0000000-0000-4000-8000-000000000001', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', 'ENDED',
        NOW() - INTERVAL 10 MINUTE, NOW() - INTERVAL 10 MINUTE + INTERVAL 25 SECOND, NOW() - INTERVAL 10 MINUTE + INTERVAL 3 SECOND,
        0.912, 'seed',
        'clips/e0000000-0000-4000-8000-000000000001.mp4',
        NOW() - INTERVAL 10 MINUTE - INTERVAL 5 SECOND, NOW() - INTERVAL 10 MINUTE + INTERVAL 30 SECOND,
        4200000, NOW() - INTERVAL 10 MINUTE + INTERVAL 50 SECOND, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000002', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', 'ENDED',
        NOW() - INTERVAL 60 MINUTE, NOW() - INTERVAL 60 MINUTE + INTERVAL 40 SECOND, NOW() - INTERVAL 60 MINUTE + INTERVAL 3 SECOND,
        0.874, 'seed',
        'clips/e0000000-0000-4000-8000-000000000002.mp4',
        NOW() - INTERVAL 60 MINUTE - INTERVAL 5 SECOND, NOW() - INTERVAL 60 MINUTE + INTERVAL 45 SECOND,
        5100000, NOW() - INTERVAL 60 MINUTE + INTERVAL 70 SECOND, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000003', 'cam-01', 'zone-201-door', 'CAUTION', 'LOITERING', 'ENDED',
        NOW() - INTERVAL 3 HOUR, NOW() - INTERVAL 3 HOUR + INTERVAL 15 SECOND, NOW() - INTERVAL 3 HOUR + INTERVAL 3 SECOND,
        0.655, 'seed',
        NULL, NULL, NULL, NULL, NULL, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000004', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', 'ENDED',
        NOW() - INTERVAL 1 DAY, NOW() - INTERVAL 1 DAY + INTERVAL 30 SECOND, NOW() - INTERVAL 1 DAY + INTERVAL 3 SECOND,
        0.801, 'seed',
        'clips/e0000000-0000-4000-8000-000000000004.mp4',
        NOW() - INTERVAL 1 DAY - INTERVAL 5 SECOND, NOW() - INTERVAL 1 DAY + INTERVAL 35 SECOND,
        4800000, NOW() - INTERVAL 1 DAY + INTERVAL 60 SECOND, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000005', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', 'ENDED',
        NOW() - INTERVAL 2 DAY, NOW() - INTERVAL 2 DAY + INTERVAL 20 SECOND, NOW() - INTERVAL 2 DAY + INTERVAL 3 SECOND,
        0.768, 'seed',
        'clips/e0000000-0000-4000-8000-000000000005.mp4',
        NOW() - INTERVAL 2 DAY - INTERVAL 5 SECOND, NOW() - INTERVAL 2 DAY + INTERVAL 25 SECOND,
        3900000, NOW() - INTERVAL 2 DAY + INTERVAL 50 SECOND, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000006', 'cam-01', 'zone-201-door', 'CAUTION', 'LOITERING', 'OPEN',
        NOW() - INTERVAL 2 MINUTE, NULL, NOW() - INTERVAL 2 MINUTE + INTERVAL 3 SECOND,
        0.603, 'seed',
        NULL, NULL, NULL, NULL, NULL, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000007', 'cam-02', 'zone-202-door', 'SUSPECT', 'INTRUSION_ATTEMPT', 'ENDED',
        NOW() - INTERVAL 5 HOUR, NOW() - INTERVAL 5 HOUR + INTERVAL 50 SECOND, NOW() - INTERVAL 5 HOUR + INTERVAL 3 SECOND,
        0.943, 'seed',
        'clips/e0000000-0000-4000-8000-000000000007.mp4',
        NOW() - INTERVAL 5 HOUR - INTERVAL 5 SECOND, NOW() - INTERVAL 5 HOUR + INTERVAL 55 SECOND,
        6300000, NOW() - INTERVAL 5 HOUR + INTERVAL 80 SECOND, NULL,
        NOW() - INTERVAL 5 HOUR + INTERVAL 30 MINUTE, 1),
    ('e0000000-0000-4000-8000-000000000008', 'cam-02', 'zone-202-door', 'CAUTION', 'LOITERING', 'ENDED',
        NOW() - INTERVAL 27 HOUR, NOW() - INTERVAL 27 HOUR + INTERVAL 12 SECOND, NOW() - INTERVAL 27 HOUR + INTERVAL 3 SECOND,
        0.621, 'seed',
        NULL, NULL, NULL, NULL, NULL, NULL,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000009', 'cam-02', 'zone-202-back', 'SUSPECT', 'DOOR_TAMPERING', 'ENDED',
        NOW() - INTERVAL 40 DAY, NOW() - INTERVAL 40 DAY + INTERVAL 35 SECOND, NOW() - INTERVAL 40 DAY + INTERVAL 3 SECOND,
        0.835, 'seed',
        'clips/e0000000-0000-4000-8000-000000000009.mp4',
        NOW() - INTERVAL 40 DAY - INTERVAL 5 SECOND, NOW() - INTERVAL 40 DAY + INTERVAL 40 SECOND,
        5500000, NOW() - INTERVAL 40 DAY + INTERVAL 60 SECOND, NOW() - INTERVAL 10 DAY,
        NULL, NULL),
    ('e0000000-0000-4000-8000-000000000010', 'cam-01', 'zone-common-entrance', 'SUSPECT', 'INTRUSION_ATTEMPT', 'ENDED',
        NOW() - INTERVAL 6 HOUR, NOW() - INTERVAL 6 HOUR + INTERVAL 45 SECOND, NOW() - INTERVAL 6 HOUR + INTERVAL 3 SECOND,
        0.889, 'seed',
        'clips/e0000000-0000-4000-8000-000000000010.mp4',
        NOW() - INTERVAL 6 HOUR - INTERVAL 5 SECOND, NOW() - INTERVAL 6 HOUR + INTERVAL 50 SECOND,
        5800000, NOW() - INTERVAL 6 HOUR + INTERVAL 70 SECOND, NULL,
        NOW() - INTERVAL 6 HOUR + INTERVAL 20 MINUTE, 1);

-- ---------------------------------------------------------------------
-- 열람 기록 (D-08: 진입은 열람만 기록). 주민 3=resident201, 4=resident202, 운영자 1
-- ---------------------------------------------------------------------
INSERT INTO event_view (event_id, user_id, first_viewed_at, last_viewed_at) VALUES
    ('e0000000-0000-4000-8000-000000000002', 3, NOW() - INTERVAL 57 MINUTE, NOW() - INTERVAL 56 MINUTE),
    ('e0000000-0000-4000-8000-000000000003', 3, NOW() - INTERVAL 170 MINUTE, NOW() - INTERVAL 170 MINUTE),
    ('e0000000-0000-4000-8000-000000000004', 3, NOW() - INTERVAL 1 DAY + INTERVAL 5 MINUTE, NOW() - INTERVAL 1 DAY + INTERVAL 5 MINUTE),
    ('e0000000-0000-4000-8000-000000000005', 3, NOW() - INTERVAL 2 DAY + INTERVAL 3 MINUTE, NOW() - INTERVAL 2 DAY + INTERVAL 40 MINUTE),
    ('e0000000-0000-4000-8000-000000000005', 1, NOW() - INTERVAL 1 DAY - INTERVAL 2 HOUR, NOW() - INTERVAL 1 DAY - INTERVAL 2 HOUR),
    ('e0000000-0000-4000-8000-000000000007', 4, NOW() - INTERVAL 5 HOUR + INTERVAL 2 MINUTE, NOW() - INTERVAL 5 HOUR + INTERVAL 2 MINUTE),
    ('e0000000-0000-4000-8000-000000000007', 1, NOW() - INTERVAL 5 HOUR + INTERVAL 25 MINUTE, NOW() - INTERVAL 5 HOUR + INTERVAL 30 MINUTE),
    ('e0000000-0000-4000-8000-000000000009', 4, NOW() - INTERVAL 40 DAY + INTERVAL 5 MINUTE, NOW() - INTERVAL 40 DAY + INTERVAL 5 MINUTE),
    ('e0000000-0000-4000-8000-000000000010', 1, NOW() - INTERVAL 6 HOUR + INTERVAL 15 MINUTE, NOW() - INTERVAL 6 HOUR + INTERVAL 20 MINUTE);

-- ---------------------------------------------------------------------
-- 주민 응답 이력 (D-06). 같은 이벤트에서 id가 가장 큰 행이 현재 응답
-- ---------------------------------------------------------------------
INSERT INTO user_response (id, event_id, user_id, response, created_at) VALUES
    (1, 'e0000000-0000-4000-8000-000000000002', 3, 'SUSPICIOUS', NOW() - INTERVAL 56 MINUTE),
    (2, 'e0000000-0000-4000-8000-000000000003', 3, 'UNSURE',     NOW() - INTERVAL 169 MINUTE),
    -- 04: NORMAL은 신고와 같이 저장 (D-06)
    (3, 'e0000000-0000-4000-8000-000000000004', 3, 'NORMAL',     NOW() - INTERVAL 1 DAY + INTERVAL 6 MINUTE),
    -- 05: 잘 모르겠어요 → 정상(신고)으로 바꿈. 현재 응답은 id 5
    (4, 'e0000000-0000-4000-8000-000000000005', 3, 'UNSURE',     NOW() - INTERVAL 2 DAY + INTERVAL 4 MINUTE),
    (5, 'e0000000-0000-4000-8000-000000000005', 3, 'NORMAL',     NOW() - INTERVAL 2 DAY + INTERVAL 40 MINUTE),
    (6, 'e0000000-0000-4000-8000-000000000007', 4, 'SUSPICIOUS', NOW() - INTERVAL 5 HOUR + INTERVAL 3 MINUTE),
    (7, 'e0000000-0000-4000-8000-000000000009', 4, 'UNSURE',     NOW() - INTERVAL 40 DAY + INTERVAL 6 MINUTE);

-- ---------------------------------------------------------------------
-- 오탐 신고 (D-06, D-07). 신고 후에는 응답이 잠김
-- ---------------------------------------------------------------------
INSERT INTO fp_report (id, event_id, response_id, reason, detail, training_consent, status, created_at) VALUES
    (1, 'e0000000-0000-4000-8000-000000000004', 3, 'RESIDENT_ENTRY',   '가족이 귀가하는 장면이에요', TRUE,  'PENDING',
        NOW() - INTERVAL 1 DAY + INTERVAL 6 MINUTE),
    (2, 'e0000000-0000-4000-8000-000000000005', 5, 'VISITOR_DELIVERY', NULL,                          FALSE, 'REVIEWED',
        NOW() - INTERVAL 2 DAY + INTERVAL 40 MINUTE);

-- ---------------------------------------------------------------------
-- 운영자 판정 (D-06, 재판정 없음). 05는 신고 건, 07은 신고 없는 이벤트를 판정한 경우
-- ---------------------------------------------------------------------
INSERT INTO operator_verdict (id, event_id, operator_id, verdict, note, created_at) VALUES
    (1, 'e0000000-0000-4000-8000-000000000005', 1, 'FALSE_POSITIVE', '택배를 문 앞에 두고 바로 떠남',
        NOW() - INTERVAL 1 DAY - INTERVAL 2 HOUR),
    (2, 'e0000000-0000-4000-8000-000000000007', 1, 'TRUE_POSITIVE',  '도어락을 여러 번 조작하는 모습이 보임',
        NOW() - INTERVAL 5 HOUR + INTERVAL 30 MINUTE);
