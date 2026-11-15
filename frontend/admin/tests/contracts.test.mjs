import test from 'node:test'
import assert from 'node:assert/strict'
import { dateBoundary, errorMessage, rectFromPoints, validateZone } from '../src/utils.js'
import { api, listAll, listReportsCombined, setToken, getToken, request } from '../src/api/client.js'

const base = { editing: false, zone_id: 'zone-201-door', camera_id: 'cam-01', name: '201호 현관', type: 'PRIVATE', rect: { x: 0.2, y: 0.1, width: 0.4, height: 0.7 }, door_lock_point: { x: 0.5, y: 0.5 }, unit_ids: [2] }

test('감시영역 입력은 프레임 범위와 전용 영역 필수 조건을 검증한다', () => {
  assert.equal(validateZone(base), '')
  assert.match(validateZone({ ...base, rect: { ...base.rect, width: 0.9 } }), /프레임/)
  assert.match(validateZone({ ...base, rect: { ...base.rect, height: 0 } }), /사각형/)
  assert.match(validateZone({ ...base, door_lock_point: null }), /도어락/)
  assert.match(validateZone({ ...base, unit_ids: [] }), /대상 세대/)
  assert.equal(validateZone({ ...base, type: 'COMMON', door_lock_point: null, unit_ids: [] }), '')
  assert.match(validateZone({ ...base, zone_id: 'Wrong ID' }), /영역 ID/)
  assert.deepEqual(rectFromPoints({ x: 0.8, y: 0.7 }, { x: 0.2, y: 0.1 }), { x: 0.2, y: 0.1, width: 0.6000000000000001, height: 0.6 })
})

test('날짜 필터는 한국 시간의 시작과 다음 날 자정을 사용한다', () => {
  assert.equal(dateBoundary('2026-11-13'), '2026-11-12T15:00:00.000Z')
  assert.equal(dateBoundary('2026-11-13', true), '2026-11-13T15:00:00.000Z')
  assert.equal(dateBoundary('', true), '')
})

test('API 경로, 인증, 본문과 페이지 처리가 문서 계약을 따른다', async () => {
  const storage = new Map()
  globalThis.sessionStorage = { getItem: (k) => storage.get(k) ?? null, setItem: (k, v) => storage.set(k, v), removeItem: (k) => storage.delete(k) }
  const calls = []
  globalThis.fetch = async (path, options) => {
    calls.push({ path, options })
    if (path.startsWith('/api/operator/units')) {
      const page = new URL(path, 'http://localhost').searchParams.get('page')
      return new Response(JSON.stringify({ items: page === '0' ? Array.from({ length: 100 }, (_, unit_id) => ({ unit_id })) : [{ unit_id: 100 }], total_count: 101 }), { status: 200 })
    }
    return new Response(JSON.stringify({ ok: true }), { status: 200 })
  }
  setToken('operator-jwt')
  await api.login('op', 'pw')
  assert.equal(calls[0].path, '/api/auth/login')
  assert.equal(calls[0].options.headers.Authorization, undefined)
  assert.deepEqual(JSON.parse(calls[0].options.body), { login_id: 'op', password: 'pw' })
  await api.verdict('event/1', { verdict: 'FALSE_POSITIVE', note: '근거' })
  assert.equal(calls[1].path, '/api/operator/events/event%2F1/verdict')
  assert.equal(calls[1].options.headers.Authorization, 'Bearer operator-jwt')
  assert.deepEqual(JSON.parse(calls[1].options.body), { verdict: 'FALSE_POSITIVE', note: '근거' })
  await api.saveZone('zone-1', { name: '변경', type: 'COMMON', rect: base.rect, door_lock_point: null, unit_ids: [] })
  assert.equal(calls[2].path, '/api/operator/zones/zone-1')
  assert.equal(calls[2].options.method, 'PUT')
  assert.deepEqual(JSON.parse(calls[2].options.body).unit_ids, [])
  const units = await listAll('units')
  assert.equal(units.length, 101)
  assert.match(calls[4].path, /page=1/)
  assert.equal(getToken(), 'operator-jwt')
})

test('인증 만료는 토큰을 지우고 백엔드 필드 오류를 표시한다', async () => {
  let expired = false
  globalThis.window = { dispatchEvent: () => { expired = true } }
  globalThis.fetch = async () => new Response(JSON.stringify({ code: 'UNAUTHORIZED', message: '만료', errors: [{ field: 'note', reason: '필수입니다.' }] }), { status: 401 })
  setToken('expired')
  await assert.rejects(request('/api/operator/reports'), (e) => { assert.match(errorMessage(e), /note: 필수입니다/); return true })
  assert.equal(getToken(), null)
  assert.equal(expired, true)
})


test('신고 목록은 대기와 완료를 페이지 경계에서도 빠짐없이 이어서 조회한다', async () => {
  const fixtures = { PENDING: Array.from({ length: 25 }, (_, i) => ({ event_id: `p${i}` })), REVIEWED: Array.from({ length: 23 }, (_, i) => ({ event_id: `r${i}` })) }
  globalThis.fetch = async (path) => {
    const params = new URL(path, 'http://localhost').searchParams
    const items = fixtures[params.get('status')]
    const page = Number(params.get('page')), size = Number(params.get('size'))
    return new Response(JSON.stringify({ items: items.slice(page * size, (page + 1) * size), page, size, total_count: items.length }), { status: 200 })
  }
  const first = await listReportsCombined(0, 20)
  const second = await listReportsCombined(1, 20)
  const third = await listReportsCombined(2, 20)
  assert.equal(first.total_count, 48)
  assert.deepEqual(second.items.map((item) => item.event_id), [...fixtures.PENDING.slice(20), ...fixtures.REVIEWED.slice(0, 15)].map((item) => item.event_id))
  assert.deepEqual(third.items.map((item) => item.event_id), fixtures.REVIEWED.slice(15).map((item) => item.event_id))
})
