export const labels = {
  PRIVATE: '세대 전용', COMMON: '공용', SUSPECT: '침입 의심', CAUTION: '주의', OPEN: '진행 중', ENDED: '종료',
  INTRUSION_ATTEMPT: '침입 시도', DOOR_TAMPERING: '문 열기 반복 시도', REPEATED_KNOCKING: '반복 두드림', LOITERING: '문 앞 서성거림', WALL_CLIMBING: '월담',
  NORMAL: '정상이에요', SUSPICIOUS: '실제 의심 상황이에요', UNSURE: '잘 모르겠어요', PENDING: '검토 대기', REVIEWED: '검토 완료',
  FALSE_POSITIVE: '오탐 확정', TRUE_POSITIVE: '정탐', INCONCLUSIVE: '판단 불가',
  RESIDENT_ENTRY: '입주민·가족 출입', VISITOR_DELIVERY: '방문객·배달·택배', MAINTENANCE: '시설 점검·관리 작업', OTHER: '기타',
  PREPARING: '클립 준비 중', READY: '재생 가능', EXPIRED: '보관 기간 만료',
}
export const label = (value) => labels[value] || value || '없음'
export const date = (value) => value ? new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value)) : '—'
export const unitNames = (units) => units?.map((unit) => unit.name).join(', ') || '없음'
export const rectFromPoints = (a, b) => ({ x: Math.min(a.x, b.x), y: Math.min(a.y, b.y), width: Math.abs(a.x - b.x), height: Math.abs(a.y - b.y) })
export function validateZone(form) {
  if (!form.name.trim()) return '위치 이름을 입력해 주세요.'
  if (!form.camera_id) return '카메라를 선택해 주세요.'
  if (!form.editing && (!/^[a-z0-9]+(-[a-z0-9]+)*$/.test(form.zone_id) || form.zone_id.length > 64)) return '영역 ID는 영문 소문자와 숫자를 하이픈으로 이어 입력해 주세요.'
  const r = form.rect
  if (!r || Object.values(r).some((v) => !Number.isFinite(v)) || r.x < 0 || r.y < 0 || r.width < 0.0001 || r.height < 0.0001 || r.x + r.width > 1.00000001 || r.y + r.height > 1.00000001) return '사각형을 프레임 안에 지정해 주세요. 너비와 높이는 0.0001 이상이어야 합니다.'
  if (form.type === 'PRIVATE' && (!form.door_lock_point || !form.unit_ids.length)) return '세대 전용 영역에는 도어락 위치와 대상 세대가 필요합니다.'
  if (form.door_lock_point && Object.values(form.door_lock_point).some((v) => !Number.isFinite(v) || v < 0 || v > 1)) return '도어락 좌표는 0부터 1 사이여야 합니다.'
  return ''
}
export const errorMessage = (error) => [error.message, ...(error.fields || []).map((field) => `${field.field}: ${field.reason || field.message}`)].join(' ')

// API의 종료 시각은 미포함이므로 한국 시간 기준 다음 날 자정을 보낸다.
export function dateBoundary(value, end = false) {
  if (!value) return ''
  const instant = new Date(`${value}T00:00:00+09:00`)
  if (end) instant.setUTCDate(instant.getUTCDate() + 1)
  return instant.toISOString()
}
