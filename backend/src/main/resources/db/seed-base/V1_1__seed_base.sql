-- =====================================================================
-- villa-guard 기본 시드 (BE-7) — 건물·세대·계정·카메라·감시영역
-- 적용: local·테스트·배포 모두 (spring.flyway.locations에 classpath:db/seed-base)
--
-- 목적: 관리 화면(A03~A05)이 Could라서 Must 단계의 건물·세대·계정·카메라·감시영역을 시드로 대신함 (D-03)
--       샘플 이벤트·응답·신고·판정은 db/seed-sample/V1_2__seed_sample.sql (local·테스트만)
--
-- 기준 (#61 리뷰에서 이창현 확인, 10/31)
--  - 건물 1개 고정 (D-03, A05는 Could)
--  - 세대당 대표 계정 1개 (D-09). 작업 명세의 '주민 5명'보다 노션 결정 문서를 따라 4세대 4명
--  - 세대 101·201·202·102호, 건물 이름 '샘플빌라' (101·201·202호는 FE 프로토타입, 102호 사용 확인)
--  - 카메라 2대·영역 4개(세대 전용 3, 공용 1)는 작업 명세 기준
--  - cam-01의 영역 2개는 contracts 3.4 예시와 id·좌표가 같음 (워커 로컬 설정과 맞추려고)
--  - 카메라 하나는 한 집 앞만 찍음 (tables.md 1.1 A1) → cam-02의 세대 전용 영역 2개는 같은 세대(202호)
--
-- 비밀번호: 모든 시드 계정 공통 'villa1234!' (BCrypt cost 10, 72바이트 이하). 레포에 공개된 값
--           배포는 첫 적용 직후 서버에서 비밀번호를 UPDATE로 바꾸고 token_version을 올림 (BE-5, 서호진)
--
-- 주의: Flyway가 한 번 적용한 뒤에는 이 파일을 고치지 않음 (체크섬 오류로 기동 실패)
--       바꿀 일이 생기면 새 마이그레이션으로 UPDATE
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
    (4, 1, '102호');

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
--  수신 상태(heartbeat)는 비워 둠 → 워커가 붙기 전까지 '미연결' (D-10)
--  local에서 '연결됨' 화면을 보려고 cam-01에 넣는 가짜 heartbeat는 샘플 시드에 있음
-- ---------------------------------------------------------------------
INSERT INTO camera (id, building_id, name, stream_url, width, height) VALUES
    ('cam-01', 1, '201호 앞', NULL, 1920, 1080),
    ('cam-02', 1, '202호 앞', NULL, 1920, 1080);

-- ---------------------------------------------------------------------
-- 감시영역 4개 (세대 전용 3, 공용 1). 좌표는 0~1, 좌상단 원점 (D-16)
-- ---------------------------------------------------------------------
INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height, door_lock_x, door_lock_y) VALUES
    -- contracts 3.4 예시 그대로
    ('zone-201-door',        'cam-01', '201호 현관', 'PRIVATE', 0.4200, 0.1800, 0.2000, 0.5500, 0.5500, 0.4700),
    ('zone-common-entrance', 'cam-01', '공동현관',   'COMMON',  0.0500, 0.1000, 0.3000, 0.8000, 0.2100, 0.5200),
    -- cam-02의 좌표는 임의 값 (실제 카메라 화면이 정해지면 A06 감시영역 지정 또는 새 마이그레이션으로 바꿈)
    ('zone-202-door',        'cam-02', '202호 현관', 'PRIVATE', 0.4000, 0.1500, 0.2200, 0.6000, 0.5600, 0.4500),
    ('zone-202-back',        'cam-02', '202호 뒷문', 'PRIVATE', 0.7000, 0.2000, 0.2500, 0.5500, 0.8000, 0.4800);

-- 세대 전용 영역 → 세대 매핑. 공용 영역은 매핑하지 않음 (D-04)
INSERT INTO zone_unit (zone_id, unit_id) VALUES
    ('zone-201-door', 2),
    ('zone-202-door', 3),
    ('zone-202-back', 3);
