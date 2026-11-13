import test from 'node:test'
import assert from 'node:assert/strict'
import { api, enterDemo, getToken, isDemo, logout } from '../src/api/client.js'

const store = new Map()
globalThis.sessionStorage = { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, String(v)), removeItem: (k) => store.delete(k) }
globalThis.fetch = () => { throw new Error('데모는 네트워크에 접근하면 안 됩니다.') }

test('데모에서는 서버 없이 목록, 열람, 판정, 감시영역 변경을 체험하고 로그아웃하면 초기화된다', async () => {
  assert.equal(enterDemo().role, 'OPERATOR')
  assert.equal(isDemo(), true)
  assert.equal((await api.me()).login_id, 'demo')
  assert.equal((await api.list('cameras')).items.length, 1)
  assert.equal((await api.list('zones', { camera_id: 'cam-demo-01' })).items.length, 2)
  assert.equal((await api.list('events', { zone_type: 'COMMON' })).total_count, 1)
  const reports = await api.list('reports', { status: 'PENDING' })
  assert.equal(reports.total_count, 1)
  const id = reports.items[0].event_id
  assert.equal((await api.detail(id)).report.reason, 'VISITOR_DELIVERY')
  assert.equal((await api.list('events', { viewed: 'true' })).total_count, 1)
  await api.check(id)
  assert.ok((await api.detail(id)).operator_checked_at)
  await api.verdict(id, { verdict: 'FALSE_POSITIVE', note: '택배 확인' })
  assert.equal((await api.list('reports', { status: 'PENDING' })).total_count, 0)
  assert.equal((await api.list('reports', { status: 'REVIEWED' })).total_count, 1)
  assert.equal((await api.detail(id)).verdict.note, '택배 확인')
  await assert.rejects(api.verdict(id, { verdict: 'INCONCLUSIVE', note: '다시 판정' }), { status: 409 })
  const saved = await api.saveZone(null, { zone_id: 'zone-test', camera_id: 'cam-demo-01', name: '테스트', type: 'PRIVATE', rect: { x: 0, y: 0, width: 1, height: 1 }, door_lock_point: { x: 0.5, y: 0.5 }, unit_ids: [1] })
  assert.equal(saved.units[0].name, '201호')
  assert.equal((await api.list('zones')).total_count, 3)
  logout()
  assert.equal(getToken(), null)
  enterDemo()
  assert.equal((await api.list('zones')).total_count, 2)
  assert.equal((await api.list('reports', { status: 'PENDING' })).total_count, 1)
  logout()
})
