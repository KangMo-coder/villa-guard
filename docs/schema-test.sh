#!/usr/bin/env bash
# =====================================================================
# docs/schema.sql 검증 테스트 (BE-6)
#
# 확인하는 것
#  1) schema.sql이 MySQL에서 오류 없이 만들어지는지
#  2) 결정 문서 규칙을 DB 제약이 실제로 막는지 (성공해야 할 것 / 실패해야 할 것)
#  3) 완료 기준의 조회(세대별 최근 이벤트, 신고 대기 목록, 내보내기 등)가 의도한 인덱스를 타는지
#
# 환경변수
#   MYSQL   : mysql 클라이언트 명령 (기본: mysql -uroot)
#   TEST_DB : 테스트용 DB 이름 (기본: villa_guard_schema_test). 매번 지우고 다시 만듦
# =====================================================================
set -u

MYSQL=${MYSQL:-"mysql -uroot"}
TEST_DB=${TEST_DB:-villa_guard_schema_test}
SCHEMA_FILE="$(cd "$(dirname "$0")" && pwd)/schema.sql"

pass=0
fail=0

# 테스트 DB에서 SQL 실행. 오류 메시지는 stdout으로 합침
run_sql() {
    $MYSQL --batch --skip-column-names "$TEST_DB" -e "$1" 2>&1
}

# 성공해야 하는 SQL
expect_ok() {
    local name=$1 sql=$2 out
    if out=$(run_sql "$sql"); then
        pass=$((pass + 1)); echo "  [PASS] $name"
    else
        fail=$((fail + 1)); echo "  [FAIL] $name"; echo "         -> $out"
    fi
}

# 지정한 MySQL 오류 코드로 실패해야 하는 SQL
#   3819: CHECK 위반 / 1062: UNIQUE 중복 / 1452: FK 없음 / 1048: NOT NULL 위반
expect_err() {
    local name=$1 code=$2 sql=$3 out
    out=$(run_sql "$sql")
    if [ $? -ne 0 ] && echo "$out" | grep -q "ERROR $code"; then
        pass=$((pass + 1)); echo "  [PASS] $name (ERROR $code)"
    else
        fail=$((fail + 1)); echo "  [FAIL] $name: ERROR $code 를 기대했지만 -> ${out:-성공}"
    fi
}

# 조회 결과가 기대값과 같은지 확인
expect_value() {
    local name=$1 expected=$2 sql=$3 out
    out=$(run_sql "$sql")
    if [ "$out" = "$expected" ]; then
        pass=$((pass + 1)); echo "  [PASS] $name = $expected"
    else
        fail=$((fail + 1)); echo "  [FAIL] $name: '$expected' 를 기대했지만 -> '$out'"
    fi
}

# 조회가 특정 인덱스를 쓰는지 EXPLAIN으로 확인
expect_index() {
    local name=$1 index=$2 sql=$3 out
    out=$(run_sql "EXPLAIN $sql")
    if echo "$out" | grep -q "$index"; then
        pass=$((pass + 1)); echo "  [PASS] $name -> $index"
    else
        fail=$((fail + 1)); echo "  [FAIL] $name: $index 를 쓰지 않음"; echo "$out" | sed 's/^/         /'
    fi
}

echo "== 0. 테스트 DB 준비: $TEST_DB"
$MYSQL -e "DROP DATABASE IF EXISTS $TEST_DB; CREATE DATABASE $TEST_DB DEFAULT CHARACTER SET utf8mb4;" || exit 1
$MYSQL -N -e "SELECT CONCAT('   MySQL ', VERSION())"

echo "== 1. 스키마 생성"
if out=$($MYSQL "$TEST_DB" < "$SCHEMA_FILE" 2>&1); then
    pass=$((pass + 1)); echo "  [PASS] schema.sql 생성"
else
    echo "  [FAIL] schema.sql 생성 실패"; echo "$out"; exit 1
fi
expect_value "테이블 수" 13 "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE();"

# ---------------------------------------------------------------------
# 공통 시드: 건물 1, 세대 2(201호, 202호), 주민 2, 운영자 1, 카메라 1, 영역 3
# ---------------------------------------------------------------------
UUID1='8f1c2a7e-3b9d-4f4e-9a51-2c6d0e7b1a10'
UUID2='1b2c3d4e-5f60-4a71-8b92-a3b4c5d6e7f8'
UUID3='0a0b0c0d-0e0f-4a1b-9c2d-3e4f5a6b7c8d'
HASH='$2a$10$abcdefghijklmnopqrstuuABCDEFGHIJKLMNOPQRSTUVWXYZ01234'

echo "== 2. 시드 입력"
expect_ok "건물·세대·사용자" "
INSERT INTO building (id, name) VALUES (1, '테스트빌라');
INSERT INTO unit (id, building_id, name) VALUES (1, 1, '201호'), (2, 1, '202호');
INSERT INTO users (id, unit_id, role, login_id, password_hash) VALUES
  (1, 1, 'RESIDENT', 'r201', '$HASH'),
  (2, 2, 'RESIDENT', 'r202', '$HASH'),
  (3, NULL, 'OPERATOR', 'op', '$HASH');"
expect_ok "카메라·영역·매핑" "
INSERT INTO camera (id, building_id, name, width, height) VALUES ('cam-01', 1, '2층 복도', 1920, 1080);
INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height, door_lock_x, door_lock_y) VALUES
  ('zone-201-door', 'cam-01', '201호 현관', 'PRIVATE', 0.42, 0.18, 0.20, 0.55, 0.55, 0.47),
  ('zone-202-door', 'cam-01', '202호 현관', 'PRIVATE', 0.70, 0.18, 0.20, 0.55, 0.80, 0.47),
  ('zone-common-entrance', 'cam-01', '공동현관', 'COMMON', 0.05, 0.10, 0.30, 0.80, NULL, NULL);
INSERT INTO zone_unit (zone_id, unit_id) VALUES ('zone-201-door', 1), ('zone-202-door', 2);"

echo "== 3. 계정 규칙 (D-02, D-09)"
expect_ok  "세대 1 : 사용자 N (201호에 두 번째 계정)" "INSERT INTO users (unit_id, role, login_id, password_hash) VALUES (1, 'RESIDENT', 'r201b', '$HASH');"
expect_err "주민인데 세대 없음" 3819 "INSERT INTO users (unit_id, role, login_id, password_hash) VALUES (NULL, 'RESIDENT', 'x1', '$HASH');"
expect_err "운영자인데 세대 있음" 3819 "INSERT INTO users (unit_id, role, login_id, password_hash) VALUES (1, 'OPERATOR', 'x2', '$HASH');"
expect_err "없는 역할" 3819 "INSERT INTO users (unit_id, role, login_id, password_hash) VALUES (1, 'ADMIN', 'x3', '$HASH');"
expect_err "login_id 중복" 1062 "INSERT INTO users (unit_id, role, login_id, password_hash) VALUES (2, 'RESIDENT', 'r201', '$HASH');"
expect_ok  "token_version 올리기 (강제 만료)" "UPDATE users SET token_version = token_version + 1 WHERE id = 1;"
expect_err "chat_id만 있고 연결 시각 없음" 3819 "UPDATE users SET telegram_chat_id = 111 WHERE id = 1;"
expect_ok  "텔레그램 연결" "UPDATE users SET telegram_chat_id = 111, telegram_linked_at = NOW() WHERE id = 1;"
expect_err "같은 chat_id를 다른 계정에 연결" 1062 "UPDATE users SET telegram_chat_id = 111, telegram_linked_at = NOW() WHERE id = 2;"
expect_err "연결 코드 형식 위반(공백)" 3819 "INSERT INTO telegram_link_code (code, user_id, expires_at) VALUES ('bad code', 1, NOW() + INTERVAL 10 MINUTE);"
expect_ok  "연결 코드 발급" "INSERT INTO telegram_link_code (code, user_id, expires_at) VALUES ('Ab_9-xY', 1, NOW() + INTERVAL 10 MINUTE);"

echo "== 4. 감시영역 규칙 (D-04, D-16)"
expect_err "세대 전용인데 도어락 위치 없음" 3819 "INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height) VALUES ('z-x1', 'cam-01', 'x', 'PRIVATE', 0.1, 0.1, 0.2, 0.2);"
expect_ok  "공용은 도어락 위치 없어도 됨" "INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height) VALUES ('zone-wall', 'cam-01', '담장', 'COMMON', 0.0, 0.0, 0.1, 0.1);"
expect_err "사각형이 프레임 밖으로 나감" 3819 "INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height) VALUES ('z-x2', 'cam-01', 'x', 'COMMON', 0.9, 0.1, 0.2, 0.2);"
expect_err "넓이 0" 3819 "INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height) VALUES ('z-x3', 'cam-01', 'x', 'COMMON', 0.1, 0.1, 0, 0.2);"
expect_err "도어락 x만 있음" 3819 "INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height, door_lock_x) VALUES ('z-x4', 'cam-01', 'x', 'COMMON', 0.1, 0.1, 0.2, 0.2, 0.5);"
expect_err "없는 영역 유형" 3819 "INSERT INTO zone (id, camera_id, name, type, rect_x, rect_y, rect_width, rect_height) VALUES ('z-x5', 'cam-01', 'x', 'WALL', 0.1, 0.1, 0.2, 0.2);"
expect_ok  "영역–세대 N:M (201호 영역을 202호에도 매핑)" "INSERT INTO zone_unit (zone_id, unit_id) VALUES ('zone-201-door', 2);"
expect_err "같은 매핑 중복" 1062 "INSERT INTO zone_unit (zone_id, unit_id) VALUES ('zone-201-door', 2);"
expect_ok  "N:M 테스트 매핑 정리" "DELETE FROM zone_unit WHERE zone_id = 'zone-201-door' AND unit_id = 2;"

echo "== 5. 이벤트 규칙 (D-05, contracts 3.1~3.3)"
expect_ok  "이벤트 생성 (워커 UUID)" "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version, debug) VALUES ('$UUID1', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', '2026-11-02 22:14:05', 0.910, 'door-gru-0.1', '{\"track_id\": 3, \"fine_code\": null}');"
expect_err "같은 event_id 재전송은 새로 저장되지 않음" 1062 "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version) VALUES ('$UUID1', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', '2026-11-02 22:14:05', 0.9, 'door-gru-0.1');"
expect_err "UUID v4 형식이 아님" 3819 "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version) VALUES ('not-a-uuid', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', NOW(), 0.9, 'm');"
expect_err "없는 행동 enum" 3819 "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version) VALUES ('$UUID2', 'cam-01', 'zone-201-door', 'SUSPECT', 'PULLING', NOW(), 0.9, 'm');"
expect_err "confidence 범위 밖" 3819 "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version) VALUES ('$UUID2', 'cam-01', 'zone-201-door', 'SUSPECT', 'INTRUSION_ATTEMPT', NOW(), 1.5, 'm');"
expect_err "없는 영역" 1452 "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version) VALUES ('$UUID2', 'cam-01', 'zone-none', 'SUSPECT', 'INTRUSION_ATTEMPT', NOW(), 0.9, 'm');"
expect_err "ENDED인데 ended_at 없음" 3819 "UPDATE event SET status = 'ENDED' WHERE id = '$UUID1';"
expect_err "ended_at이 started_at보다 이름" 3819 "UPDATE event SET status = 'ENDED', ended_at = '2026-11-02 22:00:00' WHERE id = '$UUID1';"
expect_ok  "종료 (PATCH ended_at)" "UPDATE event SET status = 'ENDED', ended_at = '2026-11-02 22:14:48' WHERE id = '$UUID1';"
expect_err "클립 키만 있고 업로드 시각 없음" 3819 "UPDATE event SET clip_key = 'clips/x.mp4' WHERE id = '$UUID1';"
expect_ok  "클립 업로드 (이벤트 상태와 무관)" "UPDATE event SET clip_key = 'clips/$UUID1.mp4', clip_uploaded_at = NOW(), clip_started_at = '2026-11-02 22:14:00', clip_ended_at = '2026-11-02 22:14:53', clip_size_bytes = 4200000 WHERE id = '$UUID1';"
expect_ok  "공용 영역 이벤트 저장" "INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version) VALUES ('$UUID3', 'cam-01', 'zone-common-entrance', 'SUSPECT', 'INTRUSION_ATTEMPT', '2026-11-02 23:00:00', 0.8, 'door-gru-0.1');"

echo "== 6. 열람 기록 (D-08)"
expect_ok  "주민 열람 기록" "INSERT INTO event_view (event_id, user_id) VALUES ('$UUID1', 1);"
expect_err "같은 사용자 열람 행 중복" 1062 "INSERT INTO event_view (event_id, user_id) VALUES ('$UUID1', 1);"
expect_ok  "다시 열람 시 last_viewed_at 갱신" "UPDATE event_view SET last_viewed_at = NOW() WHERE event_id = '$UUID1' AND user_id = 1;"
expect_ok  "운영자 열람도 같은 테이블" "INSERT INTO event_view (event_id, user_id) VALUES ('$UUID1', 3);"

echo "== 7. 응답 이력 · 오탐 신고 (D-06, D-07)"
expect_ok  "UNSURE 응답" "INSERT INTO user_response (id, event_id, user_id, response) VALUES (1, '$UUID1', 1, 'UNSURE');"
expect_ok  "응답 변경은 이력으로 추가" "INSERT INTO user_response (id, event_id, user_id, response) VALUES (2, '$UUID1', 1, 'SUSPICIOUS');"
expect_err "없는 응답 값" 3819 "INSERT INTO user_response (event_id, user_id, response) VALUES ('$UUID1', 1, 'OK');"
expect_value "현재 응답 = 가장 최근 행" SUSPICIOUS "SELECT response FROM user_response WHERE event_id = '$UUID1' ORDER BY id DESC LIMIT 1;"
expect_ok  "NORMAL 응답 + 신고를 한 트랜잭션으로" "
START TRANSACTION;
INSERT INTO user_response (id, event_id, user_id, response) VALUES (3, '$UUID1', 1, 'NORMAL');
INSERT INTO fp_report (event_id, response_id, reason, detail, training_consent) VALUES ('$UUID1', 3, 'VISITOR_DELIVERY', '택배 기사', TRUE);
COMMIT;"
expect_ok  "트랜잭션 테스트용 응답 추가" "INSERT INTO user_response (id, event_id, user_id, response) VALUES (4, '$UUID1', 1, 'NORMAL');"
expect_err "같은 이벤트 두 번째 신고 (다른 기기) → 409" 1062 "INSERT INTO fp_report (event_id, response_id, reason) VALUES ('$UUID1', 4, 'OTHER');"
expect_ok  "테스트용 응답 정리" "DELETE FROM user_response WHERE id = 4;"
expect_err "없는 신고 사유" 3819 "INSERT INTO fp_report (event_id, response_id, reason) VALUES ('$UUID3', 1, 'CAT');"
expect_ok  "기본값 확인용 신고" "INSERT INTO user_response (id, event_id, user_id, response) VALUES (5, '$UUID3', 2, 'NORMAL'); INSERT INTO fp_report (event_id, response_id, reason) VALUES ('$UUID3', 5, 'OTHER');"
expect_value "신고 기본값 (동의 0, 검토 대기)" "0	PENDING" "SELECT training_consent, status FROM fp_report WHERE event_id = '$UUID3';"
expect_ok  "응답·신고 테스트 데이터 정리" "DELETE FROM fp_report WHERE event_id = '$UUID3'; DELETE FROM user_response WHERE id = 5;"
# 신고가 없는 이벤트(UUID3)에, 이미 신고에 쓰인 응답(id 3)을 다시 연결 → response_id UNIQUE에 걸려야 함
expect_err "한 응답에 신고 두 개" 1062 "INSERT INTO fp_report (event_id, response_id, reason) VALUES ('$UUID3', 3, 'OTHER');"

echo "== 8. 운영자 판정 (D-06, D-12)"
expect_err "판정 근거가 공백" 3819 "INSERT INTO operator_verdict (event_id, operator_id, verdict, note) VALUES ('$UUID1', 3, 'FALSE_POSITIVE', '   ');"
expect_err "판정 근거 누락" 1048 "INSERT INTO operator_verdict (event_id, operator_id, verdict, note) VALUES ('$UUID1', 3, 'FALSE_POSITIVE', NULL);"
expect_err "없는 판정 값" 3819 "INSERT INTO operator_verdict (event_id, operator_id, verdict, note) VALUES ('$UUID1', 3, 'MAYBE', '근거');"
expect_ok  "판정 저장 + 신고 검토 완료 (한 트랜잭션)" "
START TRANSACTION;
INSERT INTO operator_verdict (event_id, operator_id, verdict, note) VALUES ('$UUID1', 3, 'FALSE_POSITIVE', '택배 기사가 문 앞에 머문 장면');
UPDATE fp_report SET status = 'REVIEWED' WHERE event_id = '$UUID1';
COMMIT;"
expect_err "같은 이벤트 두 번째 판정" 1062 "INSERT INTO operator_verdict (event_id, operator_id, verdict, note) VALUES ('$UUID1', 3, 'TRUE_POSITIVE', '재판정');"
expect_ok  "신고 없는 이벤트도 판정 가능 (A07 선택 판정)" "INSERT INTO operator_verdict (event_id, operator_id, verdict, note) VALUES ('$UUID3', 3, 'INCONCLUSIVE', '화질 불량');"

echo "== 9. 알림 작업 (D-10, contracts 5장)"
expect_ok  "세대 침입 알림 작업" "INSERT INTO notification (type, event_id, recipient_user_id, chat_id, dedup_key) VALUES ('RESIDENT_INTRUSION', '$UUID1', 1, 111, 'RESIDENT_INTRUSION:$UUID1:1');"
expect_err "같은 이벤트·사용자 알림 작업 중복" 1062 "INSERT INTO notification (type, event_id, recipient_user_id, chat_id, dedup_key) VALUES ('RESIDENT_INTRUSION', '$UUID1', 1, 111, 'RESIDENT_INTRUSION:$UUID1:1');"
expect_ok  "실제 의심 응답 운영자 알림" "INSERT INTO notification (type, event_id, chat_id, dedup_key) VALUES ('OPERATOR_SUSPICIOUS', '$UUID1', 999, 'OPERATOR_SUSPICIOUS:$UUID1');"
expect_err "실제 의심 운영자 알림은 이벤트당 1회" 1062 "INSERT INTO notification (type, event_id, chat_id, dedup_key) VALUES ('OPERATOR_SUSPICIOUS', '$UUID1', 999, 'OPERATOR_SUSPICIOUS:$UUID1');"
expect_ok  "카메라 중단 알림은 장애마다 새로 (dedup_key NULL 두 건)" "INSERT INTO notification (type, camera_id, chat_id) VALUES ('OPERATOR_CAMERA_DOWN', 'cam-01', 999), ('OPERATOR_CAMERA_DOWN', 'cam-01', 999);"
expect_err "주민 알림인데 수신 사용자 없음" 3819 "INSERT INTO notification (type, event_id, chat_id) VALUES ('RESIDENT_INTRUSION', '$UUID1', 111);"
expect_err "카메라 알림인데 카메라 없음" 3819 "INSERT INTO notification (type, chat_id) VALUES ('OPERATOR_CAMERA_DOWN', 999);"
expect_err "SENT인데 발송 시각 없음" 3819 "UPDATE notification SET status = 'SENT' WHERE dedup_key = 'RESIDENT_INTRUSION:$UUID1:1';"
expect_ok  "발송 성공 기록" "UPDATE notification SET status = 'SENT', sent_at = NOW(), attempt_count = 1 WHERE dedup_key = 'RESIDENT_INTRUSION:$UUID1:1';"

echo "== 10. 카메라 수신 상태 [Should] (D-10)"
expect_err "DOWN인데 원인 없음" 3819 "UPDATE camera SET health_status = 'DOWN' WHERE id = 'cam-01';"
expect_ok  "영상 수신 중단 기록" "UPDATE camera SET health_status = 'DOWN', down_reason = 'VIDEO_STALLED', health_changed_at = NOW() WHERE id = 'cam-01';"
expect_err "NORMAL로 돌아왔는데 원인이 남음" 3819 "UPDATE camera SET health_status = 'NORMAL' WHERE id = 'cam-01';"
expect_ok  "복구 기록" "UPDATE camera SET health_status = 'NORMAL', down_reason = NULL, health_changed_at = NOW() WHERE id = 'cam-01';"

# ---------------------------------------------------------------------
# 인덱스 확인: 행이 적으면 옵티마이저가 전체 스캔을 고를 수 있어 데이터를 늘림
# ---------------------------------------------------------------------
echo "== 11. 조회 인덱스 (완료 기준)"
run_sql "
INSERT INTO event (id, camera_id, zone_id, level, action, started_at, confidence, model_version)
WITH RECURSIVE seq (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 3000)
SELECT LOWER(CONCAT(LPAD(HEX(n), 8, '0'), '-0000-4000-8000-', LPAD(HEX(n), 12, '0'))),
       'cam-01', ELT(1 + n % 3, 'zone-201-door', 'zone-202-door', 'zone-common-entrance'),
       'SUSPECT', 'INTRUSION_ATTEMPT', '2026-11-01 00:00:00' + INTERVAL n MINUTE, 0.8, 'door-gru-0.1'
FROM seq;
ANALYZE TABLE event, zone_unit, fp_report, operator_verdict, notification, user_response;" > /dev/null

expect_index "세대별 최근 이벤트 (U03)" "idx_event_zone_started" "
SELECT e.id, e.started_at FROM zone_unit zu JOIN event e ON e.zone_id = zu.zone_id
WHERE zu.unit_id = 1 ORDER BY e.started_at DESC LIMIT 20"
# 등급은 이벤트가 아니라 알림 행에서 확인 (tables.md 3.13, notification.level은 V2라 이 스키마에는 없음)
expect_index "5분 재발송 제한 (감지 시각 기준)" "idx_event_zone_started" "
SELECT COUNT(*) FROM event e
WHERE e.zone_id = 'zone-201-door'
  AND e.started_at > '2026-11-02 22:09:05' AND e.started_at < '2026-11-02 22:19:05'
  AND EXISTS (SELECT 1 FROM notification n WHERE n.event_id = e.id AND n.type = 'RESIDENT_INTRUSION')"
expect_index "영역·등급·감지 시각 (U03·A07 등급 필터, 5분 재발송 제한은 쓰지 않음)" "idx_event_zone_level_started" "
SELECT COUNT(*) FROM event FORCE INDEX (idx_event_zone_level_started)
WHERE zone_id = 'zone-201-door' AND level = 'SUSPECT'
  AND started_at BETWEEN '2026-11-02 22:09:05' AND '2026-11-02 22:14:04'"
expect_index "신고 대기 목록 (A08)" "idx_fp_report_status_created" "
SELECT id, event_id, created_at FROM fp_report WHERE status = 'PENDING' ORDER BY created_at LIMIT 50"
expect_index "내보내기: 판정 완료 기간 (D-12)" "idx_operator_verdict_created" "
SELECT v.event_id FROM operator_verdict v
WHERE v.created_at >= '2026-11-01 00:00:00' AND v.created_at < '2026-12-01 00:00:00'"
expect_index "현재 응답 (최근 행 1개)" "idx_user_response_event" "
SELECT response FROM user_response WHERE event_id = '$UUID1' ORDER BY id DESC LIMIT 1"
expect_index "알림 발송 작업자" "idx_notification_pending" "
SELECT id FROM notification WHERE status = 'PENDING' AND next_attempt_at <= NOW() ORDER BY next_attempt_at LIMIT 10"
expect_index "운영자 이벤트 목록 (A07, 기간)" "idx_event_started" "
SELECT id FROM event WHERE started_at >= '2026-11-02 00:00:00' AND started_at < '2026-11-02 01:00:00' ORDER BY started_at DESC"

# 내보내기 쿼리 전체가 실행되는지 (판정 완료 + 현재 응답 + 신고 + 동의한 클립만)
expect_ok "내보내기 쿼리 실행" "
SELECT e.id AS event_id, e.camera_id, e.zone_id, e.level, e.action, e.started_at, e.ended_at,
       e.confidence, e.model_version,
       IF(r.training_consent AND e.clip_key IS NOT NULL AND e.clip_deleted_at IS NULL, e.clip_key, NULL) AS clip_file,
       (SELECT ur.response FROM user_response ur WHERE ur.event_id = e.id ORDER BY ur.id DESC LIMIT 1) AS user_response,
       r.reason AS report_reason, r.detail AS report_memo, COALESCE(r.training_consent, FALSE) AS training_consent,
       v.verdict AS operator_decision, v.note AS decision_basis, v.created_at AS reviewed_at
FROM operator_verdict v
JOIN event e ON e.id = v.event_id
LEFT JOIN fp_report r ON r.event_id = e.id
WHERE v.created_at >= '2026-01-01 00:00:00'
ORDER BY v.created_at;"

echo
echo "결과: PASS $pass / FAIL $fail"
$MYSQL -e "DROP DATABASE IF EXISTS $TEST_DB;"
[ "$fail" -eq 0 ]
