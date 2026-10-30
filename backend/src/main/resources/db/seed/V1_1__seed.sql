-- =====================================================================
-- villa-guard 시드 데이터 (BE-7) — local 프로필에서만 적용 (spring.flyway.locations에 classpath:db/seed 추가)
--
-- 목적: 관리 화면(A03~A05)이 Could라서 Must 단계의 건물·세대·계정·카메라·감시영역을 시드로 대신함 (D-03)
--       FE(이창현)가 이 데이터로 U01·U03·U04·A08 등 화면을 확인할 수 있게 응답·신고·판정 일부를 넣음
--
-- 기준
--  - 건물 1개 고정 (D-03, A05는 Could)
--  - 세대당 대표 계정 1개 (D-09). 작업 명세의 '주민 5명'보다 노션 결정 문서를 따라 4세대 4명
--  - cam-01의 영역 2개는 contracts 3.4 예시와 id·좌표가 같음 (워커 로컬 설정과 맞추려고)
--  - 세대 이름 101·201·202호, 건물 이름 '샘플빌라'는 FE 프로토타입(feat/FE-2-wireframe)과 같음
--  - 카메라 하나는 한 집 앞만 찍음 (tables.md 1.1 A1) → cam-02의 세대 전용 영역 2개는 같은 세대(202호)
--
-- [임시] 문서에 없어서 정한 값 — PR에서 이창현 확인 후 머지 전에 맞춤
--  - 네 번째 세대 이름 '102호' (영역 없음 → 주민 화면 빈 목록 확인용)
--  - 세 번째 세대 전용 영역 zone-202-back(202호 뒷문)의 위치·좌표
--  - cam-02의 이름·좌표
--
-- 시각: NOW() 기준 상대값이라 적용한 날짜 기준으로 '최근' 이벤트가 됨
--       NOW()는 세션 시간대(Asia/Seoul, JDBC 옵션)를 따름 (tables.md 1장)
-- 비밀번호: 모든 시드 계정 공통 'villa1234!' (BCrypt cost 10). 레포에 공개된 값이라 로컬 개발용
--           배포 시연(D-14: 시드 계정만 사용)에 이 시드를 쓸지, 비밀번호를 바꿔 넣을지는 BE-5와 정함
--
-- 주의: Flyway가 한 번 적용한 뒤에는 이 파일을 고치지 않음 (체크섬 오류로 기동 실패)
--       머지 전 수정이라 로컬 DB에 이미 적용했다면: docker compose down -v → up -d → 앱 다시 기동
-- =====================================================================

-- ---------------------------------------------------------------------
-- 건물·세대
-- ---------------------------------------------------------------------
INSERT INTO building (id, name, address) VALUES
    (1, '샘플빌라', NULL);

INSERT INTO unit (id, building_id, name) VALUES
    (1, 1, '101호'),
    (2, 1, '201호'),
    (3, 1, '202호'),
    (4, 1, '102호');   -- [임시] 이름 확인 필요

-- ---------------------------------------------------------------------
-- 계정: 운영자 1 + 세대당 대표 주민 1 (D-09). 텔레그램은 미연결 상태 (연결은 BE-9)
-- ---------------------------------------------------------------------
INSERT INTO users (id, unit_id, role, login_id, password_hash) VALUES
    (1, NULL, 'OPERATOR', 'operator01',  '$2a$10$Or.v1FKa88PvYcP0pawScukwsPUp0dEYKPCTOgVLeg8PNrRtHIevu'),
    (2, 1,    'RESIDENT', 'resident101', '$2a$10$Or.v1FKa88PvYcP0pawScukwsPUp0dEYKPCTOgVLeg8PNrRtHIevu'),
    (3, 2,    'RESIDENT', 'resident201', '$2a$10$Or.v1FKa88PvYcP0pawScukwsPUp0dEYKPCTOgVLeg8PNrRtHIevu'),
    (4, 3,    'RESIDENT', 'resident202', '$2a$10$Or.v1FKa88PvYcP0pawScukwsPUp0dEYKPCTOgVLeg8PNrRtHIevu'),
    (5, 4,    'RESIDENT', 'resident102', '$2a$10$Or.v1FKa88PvYcP0pawScukwsPUp0dEYKPCTOgVLeg8PNrRtHIevu');

-- ---------------------------------------------------------------------
-- 카메라 2대. RTSP 주소는 워커 로컬 설정에서 관리하므로 NULL
--  cam-01: heartbeat 있음(정상) / cam-02: heartbeat 없음 → '미연결' 표시 확인용 (D-10)
-- ---------------------------------------------------------------------
INSERT INTO camera (id, building_id, name, stream_url, width, height,
                    last_heartbeat_at, last_frame_at, last_fps, worker_version) VALUES
    ('cam-01', 1, '201호 앞', NULL, 1920, 1080,
        NOW() - INTERVAL 30 SECOND, NOW() - INTERVAL 31 SECOND, 15.00, 'seed'),
    ('cam-02', 1, '202호 앞', NULL, 1920, 1080,   -- [임시] 이름 확인 필요
        NULL, NULL, NULL, NULL);

-- ---------------------------------------------------------------------
-- 감시영역 4개 (세대 전용 3, 공용 1). 좌표는 0~1, 좌상단 원점 (D-16)
-- ---------------------------------------------------------------------
INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height, door_lock_x, door_lock_y) VALUES
    -- contracts 3.4 예시 그대로
    ('zone-201-door',        'cam-01', '201호 현관', 'PRIVATE', 0.4200, 0.1800, 0.2000, 0.5500, 0.5500, 0.4700),
    ('zone-common-entrance', 'cam-01', '공동현관',   'COMMON',  0.0500, 0.1000, 0.3000, 0.8000, 0.2100, 0.5200),
    -- [임시] 위치·좌표 확인 필요
    ('zone-202-door',        'cam-02', '202호 현관', 'PRIVATE', 0.4000, 0.1500, 0.2200, 0.6000, 0.5600, 0.4500),
    ('zone-202-back',        'cam-02', '202호 뒷문', 'PRIVATE', 0.7000, 0.2000, 0.2500, 0.5500, 0.8000, 0.4800);

-- 세대 전용 영역 → 세대 매핑. 공용 영역은 매핑하지 않음 (D-04)
INSERT INTO zone_unit (zone_id, unit_id) VALUES
    ('zone-201-door', 2),
    ('zone-202-door', 3),
    ('zone-202-back', 3);

-- ---------------------------------------------------------------------
-- 이벤트 10개 (CAUTION 3, SUSPECT 7). id는 고정 UUID v4 → 알림 링크 /events/{id} 진입 확인에 사용
--
--  #   세대·영역            등급     행동               상태   클립       주민 응답·신고·판정
--  01  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      미열람
--  02  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      SUSPICIOUS
--  03  201 zone-201-door   CAUTION  INTRUSION_ATTEMPT  ENDED  PREPARING  UNSURE
--  04  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      NORMAL + 신고 PENDING (판정 대기, A08)
--  05  201 zone-201-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      UNSURE → NORMAL + 신고 REVIEWED + 판정 FALSE_POSITIVE
--  06  201 zone-201-door   CAUTION  INTRUSION_ATTEMPT  OPEN   PREPARING  미열람 (감지 중)
--  07  202 zone-202-door   SUSPECT  INTRUSION_ATTEMPT  ENDED  READY      SUSPICIOUS + 판정 TRUE_POSITIVE (신고 없음), 운영자 확인
--  08  202 zone-202-door   CAUTION  INTRUSION_ATTEMPT  ENDED  PREPARING  미열람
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
    ('e0000000-0000-4000-8000-000000000003', 'cam-01', 'zone-201-door', 'CAUTION', 'INTRUSION_ATTEMPT', 'ENDED',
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
    ('e0000000-0000-4000-8000-000000000006', 'cam-01', 'zone-201-door', 'CAUTION', 'INTRUSION_ATTEMPT', 'OPEN',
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
    ('e0000000-0000-4000-8000-000000000008', 'cam-02', 'zone-202-door', 'CAUTION', 'INTRUSION_ATTEMPT', 'ENDED',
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
