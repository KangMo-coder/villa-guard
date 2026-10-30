-- =====================================================================
-- villa-guard 테이블 정의 (BE-6)
-- 대상: MySQL 8.4 LTS (8.0.16 이상에서도 동작: CHECK 제약 사용)
-- 설명 문서: docs/tables.md · 그림: docs/erd.png
--
-- 이 파일은 기준 DDL이며, 앱은 빌드 때 이 파일을 Flyway 첫 버전
-- (backend: db/migration/V1__schema.sql)으로 복사해 적용합니다 (BE-7).
--  - 한 번 적용된 DB가 생긴 뒤에는 이 파일을 고치지 않습니다 (주석 포함).
--    고치면 체크섬이 달라져 앱이 기동하지 않습니다.
--  - 테이블 변경은 backend/src/main/resources/db/migration/V2__설명.sql처럼
--    새 파일로 추가하고, tables.md에 반영합니다.
--
-- 공통 규칙
--  - 엔진 InnoDB, 문자셋 utf8mb4
--  - 시각은 DATETIME(초 단위, 한국 시간 그대로 저장). API에서는 +09:00을 붙여 주고받음 (contracts 1.2)
--  - DEFAULT CURRENT_TIMESTAMP는 세션 시간대를 따름 → JDBC에서 세션 시간대를 Asia/Seoul로 맞춰야 함
--    (connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true, tables.md 1장)
--  - enum은 VARCHAR + CHECK (JPA @Enumerated(EnumType.STRING)와 맞춤)
--  - 카메라·영역 id는 contracts의 문자열 id를 그대로 PK로 사용 (cam-01, zone-201-door)
--  - 이벤트 id는 AI 워커가 만든 UUID v4 문자열 (멱등 처리 기준, contracts 1.4)
--
-- 설계 방침: 규칙은 가능한 한 DB 제약(CHECK·UNIQUE·FK)으로 막음
--  앱 버그가 있어도 잘못된 데이터가 저장되지 않게 하려는 선택이며,
--  아래 가정이 깨지면 새 마이그레이션(V2 ...)으로 스키마를 고쳐야 함 (자세한 내용: tables.md 1.1)
--  A1 카메라 하나는 한 집 앞만 찍음 → 이벤트당 신고 최대 1건 (fp_report.event_id UNIQUE)
--  A2 MVP는 세대당 대표 계정 1개 (테이블은 세대 1 : 사용자 N 유지)
--  A3 판정은 이벤트당 1회, 재판정 없음 (operator_verdict.event_id UNIQUE)
--  A4 enum 값이 고정됨 → 값 추가 시 CHECK를 ALTER해야 함. 신고 사유 4개는 미확정
--  A5 이 파일을 Flyway V1으로 적용해 스키마를 만듦 (BE-7)
--     JPA ddl-auto로 만들면 CHECK 제약이 전부 빠짐
--  A6 테스트 DB도 MySQL (H2에서는 REGEXP_LIKE·JSON 때문에 실패할 수 있음)
--     → BE-7에서 Testcontainers MySQL 8.4로 테스트
--
-- 테이블을 넘나드는 규칙은 CHECK로 못 걸어서 앱에서 지킴 (목록: tables.md 1.2)
--  예: 공용 영역 매핑 금지, zone–camera 소속 검사, 신고 후 응답 잠금
-- =====================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 건물
-- ---------------------------------------------------------------------
CREATE TABLE building (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    name        VARCHAR(100) NOT NULL,
    address     VARCHAR(255) NULL,
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 2. 세대 (건물 1 : N 세대)
-- ---------------------------------------------------------------------
CREATE TABLE unit (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    building_id  BIGINT      NOT NULL,
    name         VARCHAR(20) NOT NULL,          -- 예: 201호
    created_at   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_unit_building_name (building_id, name),
    CONSTRAINT fk_unit_building FOREIGN KEY (building_id) REFERENCES building (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 3. 사용자 (세대 1 : N 사용자, D-09). 운영자는 세대가 없음
--    테이블명 users: user는 H2·PostgreSQL 예약어라 피함
-- ---------------------------------------------------------------------
CREATE TABLE users (
    id                     BIGINT      NOT NULL AUTO_INCREMENT,
    unit_id                BIGINT      NULL,                 -- 운영자는 NULL
    role                   VARCHAR(10) NOT NULL,             -- RESIDENT | OPERATOR (D-02)
    login_id               VARCHAR(50) NOT NULL,
    password_hash          CHAR(60)    NOT NULL,             -- BCrypt (D-09)
    token_version          INT         NOT NULL DEFAULT 0,   -- JWT에 담아 요청마다 비교, 올리면 기존 토큰 무효 (D-09)
    telegram_chat_id       BIGINT      NULL,                 -- 텔레그램 연결 시 저장, 해제 시 NULL
    telegram_linked_at     DATETIME    NULL,
    caution_alert_enabled  BOOLEAN     NOT NULL DEFAULT FALSE, -- [Should] U07 주의 알림 수신 (D-10, 기본 OFF)
    created_at             DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_login_id (login_id),
    UNIQUE KEY uk_users_telegram_chat_id (telegram_chat_id),
    KEY idx_users_unit (unit_id),
    CONSTRAINT fk_users_unit FOREIGN KEY (unit_id) REFERENCES unit (id),
    CONSTRAINT ck_users_role CHECK (role IN ('RESIDENT', 'OPERATOR')),
    -- 주민은 세대가 반드시 있고, 운영자는 세대가 없음
    CONSTRAINT ck_users_role_unit CHECK (
        (role = 'RESIDENT' AND unit_id IS NOT NULL) OR
        (role = 'OPERATOR' AND unit_id IS NULL)
    ),
    CONSTRAINT ck_users_token_version CHECK (token_version >= 0),
    -- 연결 시각은 chat_id와 함께만 존재
    CONSTRAINT ck_users_telegram_pair CHECK ((telegram_chat_id IS NULL) = (telegram_linked_at IS NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 4. 텔레그램 연결 코드 (아키텍처 v0.3 흐름 C, BE-9 서호진 담당)
--    t.me 딥링크 start 파라미터: 64자 이하, 영문·숫자·_·- 만 사용
-- ---------------------------------------------------------------------
CREATE TABLE telegram_link_code (
    code        VARCHAR(64) NOT NULL,
    user_id     BIGINT      NOT NULL,
    created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at  DATETIME    NOT NULL,
    used_at     DATETIME    NULL,       -- 한 번 쓰면 기록, 재사용 불가
    PRIMARY KEY (code),
    KEY idx_tlc_user (user_id),
    CONSTRAINT fk_tlc_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_tlc_code_format CHECK (REGEXP_LIKE(code, '^[A-Za-z0-9_-]{1,64}$', 'c')),
    CONSTRAINT ck_tlc_expiry CHECK (expires_at > created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 5. 카메라 (contracts 3.4~3.6, D-10, D-16)
-- ---------------------------------------------------------------------
CREATE TABLE camera (
    id                       VARCHAR(64)  NOT NULL,   -- 예: cam-01 (워커가 쓰는 camera_id)
    building_id              BIGINT       NOT NULL,
    name                     VARCHAR(100) NOT NULL,
    stream_url               VARCHAR(500) NULL,       -- RTSP 주소. 워커만 사용, 주민·운영자 API에 노출하지 않음
    width                    INT          NOT NULL,   -- 원본 프레임 해상도. 워커가 정규화 좌표에 곱함 (D-16)
    height                   INT          NOT NULL,
    config_updated_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP, -- 영역이 바뀔 때 갱신 → 워커가 5분마다 비교 (contracts 3.4)
    snapshot_key             VARCHAR(255) NULL,       -- [Should] 마지막 스냅샷 1장의 저장소 키 (contracts 3.6)
    snapshot_captured_at     DATETIME     NULL,
    -- [Should] 수신 상태 (contracts 3.5, 아키텍처 흐름 D, BE-9 서호진 담당)
    last_heartbeat_at        DATETIME     NULL,       -- NULL = 한 번도 heartbeat 없음 → '미연결' 표시만 (D-10)
    last_frame_at            DATETIME     NULL,       -- 재시작 후 null이 와도 이전 값을 유지
    null_frame_since         DATETIME     NULL,       -- 첫 프레임 전 null heartbeat를 처음 받은 시각
    last_fps                 DECIMAL(5,2) NULL,
    worker_version           VARCHAR(30)  NULL,
    health_status            VARCHAR(10)  NOT NULL DEFAULT 'NORMAL',   -- NORMAL | DOWN
    down_reason              VARCHAR(20)  NULL,       -- VIDEO_STALLED | WORKER_SILENT (DOWN일 때만)
    health_changed_at        DATETIME     NULL,
    created_at               DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_camera_building (building_id),
    CONSTRAINT fk_camera_building FOREIGN KEY (building_id) REFERENCES building (id),
    CONSTRAINT ck_camera_size CHECK (width > 0 AND height > 0),
    CONSTRAINT ck_camera_health CHECK (health_status IN ('NORMAL', 'DOWN')),
    -- 주의: CHECK는 결과가 NULL이면 통과로 봄 → NULL IN (...)을 막으려고 IS NOT NULL을 먼저 검사
    CONSTRAINT ck_camera_down_reason CHECK (
        (health_status = 'NORMAL' AND down_reason IS NULL) OR
        (health_status = 'DOWN' AND down_reason IS NOT NULL
                                AND down_reason IN ('VIDEO_STALLED', 'WORKER_SILENT'))
    )
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 6. 감시영역 (카메라 1 : N 영역, D-04, D-16)
--    좌표: 원본 전체 프레임 기준 0~1, 좌상단 원점. DECIMAL로 저장해 범위 검사를 정확하게 함
-- ---------------------------------------------------------------------
CREATE TABLE zone (
    id            VARCHAR(64)  NOT NULL,   -- 예: zone-201-door (워커가 쓰는 zone_id)
    camera_id     VARCHAR(64)  NOT NULL,
    name          VARCHAR(100) NOT NULL,   -- 화면 표시용 위치 이름 (예: 201호 현관)
    type          VARCHAR(10)  NOT NULL,   -- PRIVATE(세대 전용) | COMMON(공용)
    rect_x        DECIMAL(5,4) NOT NULL,
    rect_y        DECIMAL(5,4) NOT NULL,
    rect_width    DECIMAL(5,4) NOT NULL,
    rect_height   DECIMAL(5,4) NOT NULL,
    door_lock_x   DECIMAL(5,4) NULL,       -- door_lock_point: PRIVATE 필수, COMMON 선택 (D-16)
    door_lock_y   DECIMAL(5,4) NULL,
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_zone_camera (camera_id),
    CONSTRAINT fk_zone_camera FOREIGN KEY (camera_id) REFERENCES camera (id),
    CONSTRAINT ck_zone_type CHECK (type IN ('PRIVATE', 'COMMON')),
    -- 사각형은 프레임 안에 있어야 하고 넓이가 0보다 커야 함
    CONSTRAINT ck_zone_rect CHECK (
        rect_x >= 0 AND rect_y >= 0 AND rect_width > 0 AND rect_height > 0 AND
        rect_x + rect_width <= 1 AND rect_y + rect_height <= 1
    ),
    -- 도어락 위치는 x, y가 함께 있거나 함께 없음
    CONSTRAINT ck_zone_door_pair CHECK ((door_lock_x IS NULL) = (door_lock_y IS NULL)),
    CONSTRAINT ck_zone_door_range CHECK (
        door_lock_x IS NULL OR (door_lock_x BETWEEN 0 AND 1 AND door_lock_y BETWEEN 0 AND 1)
    ),
    -- 세대 전용 영역은 도어락 위치 필수 (D-16)
    CONSTRAINT ck_zone_private_door CHECK (type <> 'PRIVATE' OR door_lock_x IS NOT NULL)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 7. 영역–세대 매핑 (N : M, D-04)
--    공용(COMMON) 영역에는 매핑을 두지 않음 → 테이블 간 검사라 앱(BE-8)에서 검증
-- ---------------------------------------------------------------------
CREATE TABLE zone_unit (
    zone_id     VARCHAR(64) NOT NULL,
    unit_id     BIGINT      NOT NULL,
    created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (zone_id, unit_id),
    KEY idx_zone_unit_unit (unit_id, zone_id),   -- 세대 → 영역 (세대별 이벤트 조회, 주민 접근 권한 확인)
    CONSTRAINT fk_zone_unit_zone FOREIGN KEY (zone_id) REFERENCES zone (id),
    CONSTRAINT fk_zone_unit_unit FOREIGN KEY (unit_id) REFERENCES unit (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 8. 이벤트 (D-05, contracts 2장·3.1~3.3)
--    - 대상 세대는 저장하지 않음: zone → zone_unit 매핑으로 결정 (D-05)
--    - zone이 camera에 속하는지(ZONE_CAMERA_MISMATCH)는 수신 API에서 검증
--    - 클립 상태는 컬럼으로 두지 않고 clip_key·clip_deleted_at으로 판단
--      (clip_key NULL → 준비 중, clip_deleted_at NOT NULL → 보관 만료)
-- ---------------------------------------------------------------------
CREATE TABLE event (
    id                   CHAR(36)     NOT NULL,   -- 워커가 만든 UUID v4 (event_id)
    camera_id            VARCHAR(64)  NOT NULL,
    zone_id              VARCHAR(64)  NOT NULL,
    level                VARCHAR(10)  NOT NULL,   -- CAUTION | SUSPECT
    action               VARCHAR(20)  NOT NULL,   -- contracts 4장 5종 (Must는 INTRUSION_ATTEMPT만 수신)
    status               VARCHAR(10)  NOT NULL DEFAULT 'OPEN',  -- OPEN | ENDED
    started_at           DATETIME     NOT NULL,   -- 조건 충족 구간의 첫 구간 시작 (5분 재발송 제한 기준, D-10)
    ended_at             DATETIME     NULL,       -- 마지막 감지 시각, PATCH로 한 번만 설정
    received_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP, -- 백엔드 수신 시각 (지연 도착 'N분 전 감지', 발송 지연 측정)
    confidence           DECIMAL(4,3) NOT NULL,   -- 0~1, 구간 최댓값. 운영자 화면에만 표시
    model_version        VARCHAR(50)  NOT NULL,
    debug                JSON         NULL,       -- 검증·표시하지 않음 (contracts 3.1)
    -- 클립 (contracts 3.3, D-11)
    clip_key             VARCHAR(255) NULL,       -- 저장소 내부 키. API에는 만료되는 재생 URL로만 제공
    clip_started_at      DATETIME     NULL,       -- started_at − 5초
    clip_ended_at        DATETIME     NULL,       -- ended_at + 5초
    clip_size_bytes      INT          NULL,
    clip_uploaded_at     DATETIME     NULL,
    clip_deleted_at      DATETIME     NULL,       -- [Should] 30일 보관 후 삭제 시각 (D-11)
    -- 운영자 처리 상태 (D-08: 주민 확인 상태와 별도)
    operator_checked_at  DATETIME     NULL,
    operator_checked_by  BIGINT       NULL,
    updated_at           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 세대별 최근 이벤트(U03) + 5분 재발송 제한 조회: zone_unit → event
    KEY idx_event_zone_started (zone_id, started_at),
    KEY idx_event_zone_level_started (zone_id, level, started_at),
    -- 운영자 이벤트 목록(A07): 기간 필터
    KEY idx_event_started (started_at),
    -- [Should] 클립 30일 삭제 대상 찾기
    KEY idx_event_clip_retention (clip_deleted_at, clip_uploaded_at),
    KEY idx_event_camera (camera_id),
    KEY idx_event_checked_by (operator_checked_by),
    CONSTRAINT fk_event_camera FOREIGN KEY (camera_id) REFERENCES camera (id),
    CONSTRAINT fk_event_zone FOREIGN KEY (zone_id) REFERENCES zone (id),
    CONSTRAINT fk_event_checked_by FOREIGN KEY (operator_checked_by) REFERENCES users (id),
    CONSTRAINT ck_event_id_format CHECK (REGEXP_LIKE(id, '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$', 'c')),
    CONSTRAINT ck_event_level CHECK (level IN ('CAUTION', 'SUSPECT')),
    CONSTRAINT ck_event_action CHECK (action IN (
        'INTRUSION_ATTEMPT', 'DOOR_TAMPERING', 'REPEATED_KNOCKING', 'LOITERING', 'WALL_CLIMBING'
    )),
    CONSTRAINT ck_event_status CHECK (status IN ('OPEN', 'ENDED')),
    -- ENDED ⇔ ended_at 있음 (contracts 3.2)
    CONSTRAINT ck_event_status_ended CHECK ((status = 'ENDED') = (ended_at IS NOT NULL)),
    CONSTRAINT ck_event_time_order CHECK (ended_at IS NULL OR ended_at >= started_at),
    CONSTRAINT ck_event_confidence CHECK (confidence BETWEEN 0 AND 1),
    -- 클립 키와 업로드 시각은 함께 존재
    CONSTRAINT ck_event_clip_pair CHECK ((clip_key IS NULL) = (clip_uploaded_at IS NULL)),
    CONSTRAINT ck_event_checked_pair CHECK ((operator_checked_at IS NULL) = (operator_checked_by IS NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 9. 열람 기록 (D-08: U04 진입은 열람만 기록, 확인 상태는 바꾸지 않음)
--    주민·운영자 모두 사용자별로 기록 (운영자 열람 = A07 진입)
-- ---------------------------------------------------------------------
CREATE TABLE event_view (
    event_id         CHAR(36) NOT NULL,
    user_id          BIGINT   NOT NULL,
    first_viewed_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_viewed_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (event_id, user_id),
    KEY idx_event_view_user (user_id),
    CONSTRAINT fk_event_view_event FOREIGN KEY (event_id) REFERENCES event (id),
    CONSTRAINT fk_event_view_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_event_view_order CHECK (last_viewed_at >= first_viewed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 10. 사용자 응답 이력 (D-06, D-08)
--     - 바꿀 때마다 행 추가, 같은 이벤트에서 id가 가장 큰 행이 현재 응답
--     - 신고(fp_report)가 생긴 뒤에는 추가 금지 → 앱에서 이벤트 행 잠금 후 검사
--     - NORMAL은 신고와 같은 트랜잭션에서만 저장
-- ---------------------------------------------------------------------
CREATE TABLE user_response (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    event_id    CHAR(36)    NOT NULL,
    user_id     BIGINT      NOT NULL,
    response    VARCHAR(10) NOT NULL,   -- NORMAL | SUSPICIOUS | UNSURE
    created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 현재 응답: WHERE event_id = ? ORDER BY id DESC LIMIT 1
    KEY idx_user_response_event (event_id, id),
    KEY idx_user_response_user (user_id),
    CONSTRAINT fk_user_response_event FOREIGN KEY (event_id) REFERENCES event (id),
    CONSTRAINT fk_user_response_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_user_response_value CHECK (response IN ('NORMAL', 'SUSPICIOUS', 'UNSURE'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 11. 오탐 신고 (D-06, D-07, D-11)
--     - event_id UNIQUE: 이벤트당 1회. 여러 기기 동시 제출도 DB가 막음 → 409
--     - response_id UNIQUE: NORMAL 응답 1 : 신고 0..1. 신고자 = 그 응답의 user_id
--     - status: 판정 저장과 같은 트랜잭션에서 REVIEWED로 바꿈 (신고 대기 목록 인덱스용)
-- ---------------------------------------------------------------------
CREATE TABLE fp_report (
    id                BIGINT      NOT NULL AUTO_INCREMENT,
    event_id          CHAR(36)    NOT NULL,
    response_id       BIGINT      NOT NULL,
    reason            VARCHAR(20) NOT NULL,   -- 화면 문서 U05 사유 4종 (코드명은 BE-2에서 확정)
    detail            TEXT        NULL,       -- 선택 설명 (내보내기 report_memo)
    training_consent  BOOLEAN     NOT NULL DEFAULT FALSE,  -- 학습 활용 동의, 기본 미동의 (D-11)
    status            VARCHAR(10) NOT NULL DEFAULT 'PENDING',  -- PENDING(검토 대기) | REVIEWED(검토 완료)
    created_at        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fp_report_event (event_id),
    UNIQUE KEY uk_fp_report_response (response_id),
    -- 신고 대기 목록(A08): WHERE status = 'PENDING' ORDER BY created_at
    KEY idx_fp_report_status_created (status, created_at),
    CONSTRAINT fk_fp_report_event FOREIGN KEY (event_id) REFERENCES event (id),
    CONSTRAINT fk_fp_report_response FOREIGN KEY (response_id) REFERENCES user_response (id),
    CONSTRAINT ck_fp_report_reason CHECK (reason IN ('RESIDENT_ENTRY', 'VISITOR_DELIVERY', 'MAINTENANCE', 'OTHER')),
    CONSTRAINT ck_fp_report_status CHECK (status IN ('PENDING', 'REVIEWED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 12. 운영자 판정 (D-06, D-12)
--     - event_id UNIQUE: 이벤트 1 : 판정 0..1. 신고 건은 event_id로 신고와 연결 (report_id는 두지 않음)
--     - MVP는 재판정 없음(행 1개, 수정 불가) → 판정 이력 테이블 없음
-- ---------------------------------------------------------------------
CREATE TABLE operator_verdict (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    event_id     CHAR(36)    NOT NULL,
    operator_id  BIGINT      NOT NULL,
    verdict      VARCHAR(20) NOT NULL,   -- FALSE_POSITIVE | TRUE_POSITIVE | INCONCLUSIVE
    note         TEXT        NOT NULL,   -- 판정 근거 필수 (내보내기 decision_basis)
    created_at   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,   -- 내보내기 reviewed_at
    PRIMARY KEY (id),
    UNIQUE KEY uk_operator_verdict_event (event_id),
    -- 내보내기(D-12, '판정 완료' 기준): WHERE created_at BETWEEN ? AND ?
    KEY idx_operator_verdict_created (created_at),
    KEY idx_operator_verdict_operator (operator_id),
    CONSTRAINT fk_operator_verdict_event FOREIGN KEY (event_id) REFERENCES event (id),
    CONSTRAINT fk_operator_verdict_operator FOREIGN KEY (operator_id) REFERENCES users (id),
    CONSTRAINT ck_operator_verdict_value CHECK (verdict IN ('FALSE_POSITIVE', 'TRUE_POSITIVE', 'INCONCLUSIVE')),
    -- 공백만 있는 근거 금지
    CONSTRAINT ck_operator_verdict_note CHECK (CHAR_LENGTH(TRIM(note)) > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ---------------------------------------------------------------------
-- 13. 알림 작업 + 발송 기록 (Transactional Outbox, contracts 5장, 아키텍처 7·8장, D-10)
--     - 이벤트 저장과 같은 트랜잭션에서 PENDING 행을 넣고, 발송 작업자가 읽어 보냄
--     - chat_id: 실제로 보낸(보낼) 수신처. 주민은 users.telegram_chat_id, 운영자는 설정값
--     - dedup_key UNIQUE: 같은 작업이 두 번 생기지 않게 DB가 보장
--         RESIDENT_INTRUSION:<event_id>:<user_id>
--         OPERATOR_SUSPICIOUS:<event_id>   ← 실제 의심 응답 운영자 알림 이벤트당 1회
--         카메라 중단·복구는 장애마다 새로 생기므로 NULL
-- ---------------------------------------------------------------------
CREATE TABLE notification (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    type               VARCHAR(30)  NOT NULL,
    event_id           CHAR(36)     NULL,
    camera_id          VARCHAR(64)  NULL,
    recipient_user_id  BIGINT       NULL,     -- 주민 알림일 때만
    chat_id            BIGINT       NOT NULL,
    status             VARCHAR(10)  NOT NULL DEFAULT 'PENDING',  -- PENDING | SENT | FAILED
    attempt_count      INT          NOT NULL DEFAULT 0,
    next_attempt_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at            DATETIME     NULL,     -- 텔레그램 접수 성공 시각 (발송 지연 측정)
    last_error         VARCHAR(500) NULL,
    dedup_key          VARCHAR(100) NULL,
    created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_notification_dedup (dedup_key),
    -- 발송 작업자: WHERE status = 'PENDING' AND next_attempt_at <= NOW()
    KEY idx_notification_pending (status, next_attempt_at),
    KEY idx_notification_event (event_id),
    KEY idx_notification_camera (camera_id),
    KEY idx_notification_recipient (recipient_user_id),
    CONSTRAINT fk_notification_event FOREIGN KEY (event_id) REFERENCES event (id),
    CONSTRAINT fk_notification_camera FOREIGN KEY (camera_id) REFERENCES camera (id),
    CONSTRAINT fk_notification_recipient FOREIGN KEY (recipient_user_id) REFERENCES users (id),
    CONSTRAINT ck_notification_type CHECK (type IN (
        'RESIDENT_INTRUSION', 'OPERATOR_SUSPICIOUS', 'OPERATOR_CAMERA_DOWN', 'OPERATOR_CAMERA_RECOVERED'
    )),
    CONSTRAINT ck_notification_status CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    CONSTRAINT ck_notification_sent CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
    CONSTRAINT ck_notification_attempt CHECK (attempt_count >= 0),
    -- 유형별로 필요한 대상이 있어야 함
    CONSTRAINT ck_notification_target CHECK (
        (type = 'RESIDENT_INTRUSION'   AND event_id IS NOT NULL AND recipient_user_id IS NOT NULL) OR
        (type = 'OPERATOR_SUSPICIOUS'  AND event_id IS NOT NULL AND recipient_user_id IS NULL) OR
        (type IN ('OPERATOR_CAMERA_DOWN', 'OPERATOR_CAMERA_RECOVERED')
                                       AND camera_id IS NOT NULL AND recipient_user_id IS NULL)
    )
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
