#!/usr/bin/env bash
# =====================================================================
# docs/openapi.yaml 검증 테스트 (BE-2)
# 1) OpenAPI 문법·참조 검사 (Redocly CLI lint, npx로 실행해 레포에 의존성 추가 없음)
# 2) 공통 규약 'API 목록'·api-conventions.md 8장 경로 중 아직 없는 것 표시(경고)
# 3) 규약 검사: 모든 오류 응답이 ErrorResponse를 쓰는지, 태그·보안 스킴이 규약대로인지
#
# 실행: bash docs/openapi-test.sh   (레포 루트에서, Node.js 18 이상 · Python 3 + PyYAML 필요)
# =====================================================================
set -u
cd "$(dirname "$0")/.."
SPEC="docs/openapi.yaml"
FAIL=0

echo "== 1. Redocly lint =="
# recommended 규칙 중 이 프로젝트에 맞지 않는 것만 끔
#  - operation-4xx-response: /health는 4xx가 없음
#  - no-server-example.com / no-unused-components: 초안 단계라 경고만
if npx --yes @redocly/cli@1.25.11 lint "$SPEC" \
    --skip-rule operation-4xx-response \
    --skip-rule no-unused-components \
    --format stylish; then
  echo "PASS lint"
else
  echo "FAIL lint"; FAIL=1
fi

echo
echo "== 2·3. 경로·규약 검사 =="
python3 - "$SPEC" <<'PY' || FAIL=1
import sys, yaml

spec = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
paths = spec.get("paths", {})
fail = 0

def ok(msg):  print(f"PASS {msg}")
def ng(msg):
    global fail
    fail = 1
    print(f"FAIL {msg}")
def warn(msg): print(f"WARN {msg}")

# ---- 2. 경로 존재 ----
# 담당자별로 PR을 나눠 올리므로 아직 없는 경로는 경고만 합니다.
# 경로가 있으면 3번 규약 검사를 받습니다.
planned = [
    # 서호진 (#49 공통 뼈대 포함)
    ("post",  "/api/auth/login",                        "서호진 #49"),
    ("get",   "/api/me",                                "서호진 #49"),
    ("post",  "/api/events",                            "서호진 Must"),
    ("patch", "/api/events/{event_id}",                 "서호진 Must"),
    ("get",   "/api/me/home",                           "서호진 Should (U02)"),
    ("get",   "/api/me/events",                         "서호진 Must (U03)"),
    ("post",  "/api/me/telegram",                       "서호진 Must (U07)"),
    ("get",   "/api/me/telegram",                       "서호진 Must (U07)"),
    ("delete","/api/me/telegram",                       "서호진 Must (U07)"),
    ("get",   "/api/me/settings",                       "서호진 Should (U07)"),
    ("patch", "/api/me/settings",                       "서호진 Should (U07)"),
    ("post",  "/api/cameras/{camera_id}/heartbeat",     "서호진 Should"),
    # 남주연 Must
    ("get",   "/api/events/{event_id}",                 "남주연 Must (U04)"),
    ("post",  "/api/events/{event_id}/response",        "남주연 Must (U04)"),
    ("post",  "/api/events/{event_id}/report",          "남주연 Must (U05)"),
    ("get",   "/health",                                "남주연 Must"),
    ("get",   "/api/operator/reports",                  "남주연 Must (A08)"),
    ("post",  "/api/operator/events/{event_id}/verdict","남주연 Must (A08)"),
    ("get",   "/api/operator/export",                   "남주연 Must"),
    ("post",  "/api/events/{event_id}/clip",            "남주연 Must (워커)"),
    ("get",   "/api/cameras/{camera_id}/config",        "남주연 Must (워커)"),
    # 남주연 Should·Could
    ("put",   "/api/cameras/{camera_id}/snapshot",      "남주연 Should"),
    ("get",   "/api/operator/cameras/{camera_id}/snapshot", "남주연 Should"),
    ("get",   "/api/operator/events",                   "A07 Should"),
    ("post",  "/api/operator/events/{event_id}/check",  "A07 Should"),
    ("get",   "/api/operator/zones",                    "남주연 Should"),
    ("get",   "/api/operator/cameras",                  "남주연 Could"),
    ("get",   "/api/operator/buildings",                "남주연 Could"),
    ("get",   "/api/operator/units",                    "남주연 Could"),
    ("get",   "/api/operator/users",                    "남주연 Could"),
]
for m, p, who in planned:
    if m in paths.get(p, {}):
        ok(f"{m.upper()} {p}")
    else:
        warn(f"아직 없음 ({who}): {m.upper()} {p}")

# ---- 3. 규약 ----
METHODS = {"get", "post", "put", "patch", "delete"}
ALLOWED_TAGS = {"인증", "공용", "주민", "운영자", "워커"}
schemes = set(spec.get("components", {}).get("securitySchemes", {}))
(ok if schemes == {"bearerAuth", "workerKey"} else ng)(f"보안 스킴 = {sorted(schemes)}")

comp_resp = spec.get("components", {}).get("responses", {})

def error_schema_ok(resp):
    """오류 응답이 ErrorResponse를 참조하는지 (공통 응답 $ref 포함)"""
    if "$ref" in resp:
        name = resp["$ref"].split("/")[-1]
        resp = comp_resp.get(name, {})
    content = resp.get("content", {})
    if not content:
        return False
    for media in content.values():
        if media.get("schema", {}).get("$ref") != "#/components/schemas/ErrorResponse":
            return False
    return True

op_ids = set()
for p, item in paths.items():
    for m, op in item.items():
        if m not in METHODS:
            continue
        where = f"{m.upper()} {p}"
        tags = op.get("tags", [])
        if len(tags) != 1 or tags[0] not in ALLOWED_TAGS:
            ng(f"{where}: 태그는 {sorted(ALLOWED_TAGS)} 중 하나여야 함 (지금 {tags})")
        oid = op.get("operationId")
        if not oid or oid in op_ids:
            ng(f"{where}: operationId 없음 또는 중복")
        op_ids.add(oid)
        # 보안: 워커 태그는 workerKey, 나머지는 bearerAuth 또는 인증 없음
        sec = op.get("security")
        names = {k for s in (sec or []) for k in s}
        if tags and tags[0] == "워커" and names != {"workerKey"}:
            ng(f"{where}: 워커 API는 workerKey만")
        if tags and tags[0] != "워커" and "workerKey" in names:
            ng(f"{where}: 주민·운영자 API에 workerKey 금지")
        if sec is None:
            ng(f"{where}: security를 명시해야 함 (인증 없으면 [])")
        # 오류 응답 형식 통일
        for code, resp in op.get("responses", {}).items():
            if str(code)[0] in "45" and not error_schema_ok(resp):
                ng(f"{where} {code}: 오류 응답은 ErrorResponse여야 함")
        # JWT API는 401 필수
        if "bearerAuth" in names and "401" not in op.get("responses", {}):
            ng(f"{where}: JWT API는 401 응답 필요")

if not fail:
    ok("태그·operationId·보안·오류 형식 규약")
sys.exit(fail)
PY

echo
if [ "$FAIL" -eq 0 ]; then
  echo "모든 검사 통과"
else
  echo "실패한 검사가 있습니다"
fi
exit "$FAIL"
