import { ApiError } from './client.js'

const DATA_KEY = 'villa-guard-operator-demo-data'
export const DEMO_TOKEN = 'villa-guard-demo-only'
export const demoUser = { user_id: 0, login_id: 'demo', role: 'OPERATOR' }
const clone = (value) => structuredClone(value)
const ago = (minutes) => new Date(Date.now() - minutes * 60000).toISOString()

function initialData() {
  const units = [{ unit_id: 1, building_id: 1, name: '201호' }, { unit_id: 2, building_id: 1, name: '202호' }]
  const cameras = [{ camera_id: 'cam-demo-01', building_id: 1, name: '복도 카메라', width: 1920, height: 1080, config_updated_at: ago(60) }]
  const zones = [
    { zone_id: 'zone-demo-201', camera_id: 'cam-demo-01', name: '201호 현관', type: 'PRIVATE', rect: { x: 0.12, y: 0.12, width: 0.35, height: 0.75 }, door_lock_point: { x: 0.32, y: 0.5 }, units: [{ unit_id: 1, name: '201호' }], created_at: ago(43200), updated_at: ago(60) },
    { zone_id: 'zone-demo-common', camera_id: 'cam-demo-01', name: '공동현관', type: 'COMMON', rect: { x: 0.55, y: 0.1, width: 0.35, height: 0.8 }, door_lock_point: null, units: [], created_at: ago(43200), updated_at: ago(60) },
  ]
  const events = [
    { event_id: 'demo-event-001', camera_id: 'cam-demo-01', zone_id: 'zone-demo-201', level: 'SUSPECT', action: 'INTRUSION_ATTEMPT', status: 'ENDED', started_at: ago(30), ended_at: ago(29), confidence: 0.91, clip_status: 'PREPARING', viewed: false, response: 'NORMAL', operator_checked_at: null, verdict: null, report: { report_id: 1, reason: 'VISITOR_DELIVERY', detail: '방문 예정이던 택배 기사님입니다.', training_consent: false, status: 'PENDING', reporter_user_id: 3, created_at: ago(20) } },
    { event_id: 'demo-event-002', camera_id: 'cam-demo-01', zone_id: 'zone-demo-common', level: 'SUSPECT', action: 'INTRUSION_ATTEMPT', status: 'ENDED', started_at: ago(145), ended_at: ago(144), confidence: 0.84, clip_status: 'PREPARING', viewed: false, response: null, operator_checked_at: null, verdict: null, report: null },
    { event_id: 'demo-event-003', camera_id: 'cam-demo-01', zone_id: 'zone-demo-201', level: 'CAUTION', action: 'LOITERING', status: 'ENDED', started_at: ago(1480), ended_at: ago(1479), confidence: 0.74, clip_status: 'EXPIRED', viewed: false, response: 'UNSURE', operator_checked_at: null, verdict: null, report: null },
  ]
  return { units, cameras, zones, events }
}
const read = () => {
  try { const value = sessionStorage.getItem(DATA_KEY); return value ? JSON.parse(value) : initialData() } catch { return initialData() }
}
const write = (data) => sessionStorage.setItem(DATA_KEY, JSON.stringify(data))
export const resetDemo = () => sessionStorage.removeItem(DATA_KEY)
export const startDemo = () => write(initialData())
function getEvent(data, id) {
  const event = data.events.find((item) => item.event_id === id)
  if (!event) throw new ApiError(404, { message: '이벤트를 찾을 수 없습니다.' })
  const zone = data.zones.find((item) => item.zone_id === event.zone_id)
  return { ...event, zone_name: zone?.name || event.zone_id, zone_type: zone?.type || 'COMMON', units: zone?.units || [], confirmed: !!event.response, report_status: event.report?.status || null }
}
function page(items, query) {
  const number = Number(query.page || 0), size = Number(query.size || 20)
  return { items: items.slice(number * size, (number + 1) * size), page: number, size, total_count: items.length }
}
export function list(resource, query = {}) {
  const data = read()
  if (resource === 'cameras' || resource === 'units') return clone(page(data[resource], query))
  if (resource === 'zones') return clone(page(data.zones.filter((z) => !query.camera_id || z.camera_id === query.camera_id), query))
  if (resource === 'events') {
    const events = data.events.map((event) => getEvent(data, event.event_id)).filter((e) =>
      (!query.from || e.started_at >= query.from) && (!query.to || e.started_at < query.to) &&
      (!query.zone_type || e.zone_type === query.zone_type) && (!query.unit_id || e.units.some((u) => u.unit_id === Number(query.unit_id))) &&
      (!query.level || e.level === query.level) && (!query.action || e.action === query.action) &&
      (query.viewed === '' || query.viewed == null || e.viewed === (String(query.viewed) === 'true')))
    return clone(page(events.map((e) => ({ ...e, verdict: e.verdict?.verdict || null })), query))
  }
  if (resource === 'reports') {
    const reports = data.events.filter((e) => e.report && e.report.status === (query.status || 'PENDING')).map((e) => ({ ...getEvent(data, e.event_id), ...e.report, verdict: e.verdict?.verdict || null })).sort((a, b) => a.created_at.localeCompare(b.created_at))
    return clone(page(reports, query))
  }
  throw new ApiError(404, { message: '데모 데이터를 찾을 수 없습니다.' })
}
export function detail(id) {
  const data = read(), event = getEvent(data, id)
  data.events.find((e) => e.event_id === id).viewed = true
  write(data)
  return clone({ ...event, viewed: true, current_response: event.response ? { response: event.response } : null, clip_url: null })
}
export function check(id) {
  const data = read(); getEvent(data, id)
  const event = data.events.find((e) => e.event_id === id)
  event.operator_checked_at ||= new Date().toISOString()
  write(data)
  return { event_id: id, operator_checked_at: event.operator_checked_at }
}
export function verdict(id, body) {
  const data = read(); getEvent(data, id)
  const event = data.events.find((e) => e.event_id === id)
  if (event.verdict) throw new ApiError(409, { message: '이미 판정한 이벤트입니다.', code: 'VERDICT_ALREADY_EXISTS' })
  if (!body.note?.trim() || !['FALSE_POSITIVE', 'TRUE_POSITIVE', 'INCONCLUSIVE'].includes(body.verdict)) throw new ApiError(400, { message: '판정과 근거를 입력해 주세요.' })
  event.verdict = { verdict: body.verdict, note: body.note.trim(), operator_id: 0, created_at: new Date().toISOString() }
  if (event.report) event.report.status = 'REVIEWED'
  write(data)
  return clone({ event_id: id, verdict: event.verdict, report_status: event.report?.status || null })
}
export function saveZone(id, body) {
  const data = read(), now = new Date().toISOString()
  const current = id ? data.zones.find((z) => z.zone_id === id) : null
  if (id && !current) throw new ApiError(404, { message: '영역을 찾을 수 없습니다.' })
  if (!id && data.zones.some((z) => z.zone_id === body.zone_id)) throw new ApiError(409, { message: '이미 사용 중인 영역 ID입니다.' })
  const units = data.units.filter((u) => body.unit_ids.includes(u.unit_id)).map(({ unit_id, name }) => ({ unit_id, name }))
  const zone = { zone_id: id || body.zone_id, camera_id: current?.camera_id || body.camera_id, name: body.name, type: body.type, rect: body.rect, door_lock_point: body.door_lock_point, units, created_at: current?.created_at || now, updated_at: now }
  if (current) Object.assign(current, zone); else data.zones.push(zone)
  write(data)
  return clone(zone)
}
