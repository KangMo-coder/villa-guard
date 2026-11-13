import * as demo from './demo.js'

const TOKEN_KEY = 'villa-guard-operator-token'

export const getToken = () => sessionStorage.getItem(TOKEN_KEY)
export const setToken = (value) => value ? sessionStorage.setItem(TOKEN_KEY, value) : sessionStorage.removeItem(TOKEN_KEY)
export const isDemo = () => getToken() === demo.DEMO_TOKEN
export const enterDemo = () => { demo.startDemo(); setToken(demo.DEMO_TOKEN); return demo.demoUser }
export const logout = () => { if (isDemo()) demo.resetDemo(); setToken(null) }

const demoCall = (operation, args, signal) => {
  if (signal?.aborted) return Promise.reject(new DOMException('요청이 취소되었습니다.', 'AbortError'))
  try { return Promise.resolve(demo[operation](...args)) } catch (error) { return Promise.reject(error) }
}

export class ApiError extends Error {
  constructor(status, body = {}) {
    super(body.message || '요청을 처리하지 못했습니다. 다시 시도해 주세요.')
    this.status = status
    this.code = body.code
    this.fields = body.errors || []
  }
}

export async function request(path, { method = 'GET', body, signal, publicRequest = false } = {}) {
  const token = getToken()
  let response
  try {
    response = await fetch(`${import.meta.env?.VITE_API_BASE_URL || ''}${path}`, {
      method, signal,
      headers: { Accept: 'application/json', ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}), ...(!publicRequest && token ? { Authorization: `Bearer ${token}` } : {}) },
      ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
    })
  } catch (error) {
    if (error.name === 'AbortError') throw error
    throw new ApiError(0, { message: '서버에 연결할 수 없습니다. API 연결 상태를 확인해 주세요.' })
  }
  const data = response.status === 204 ? null : await response.json().catch(() => null)
  if (!response.ok) {
    if (response.status === 401 && !publicRequest && getToken() === token) {
      setToken(null)
      window.dispatchEvent(new Event('villa-guard:expired'))
    }
    throw new ApiError(response.status, data || {})
  }
  if (data === null && response.status !== 204) throw new ApiError(0, { message: '서버 응답을 읽을 수 없습니다. API 연결 설정을 확인해 주세요.' })
  return data
}

export const api = {
  login: (login_id, password) => request('/api/auth/login', { method: 'POST', body: { login_id, password }, publicRequest: true }),
  me: (signal) => isDemo() ? Promise.resolve(demo.demoUser) : request('/api/me', { signal }),
  list: (resource, query = {}, signal) => {
    if (isDemo()) return demoCall('list', [resource, query], signal)
    const params = new URLSearchParams(Object.entries(query).filter(([, value]) => value !== '' && value !== undefined && value !== null))
    return request(`/api/operator/${resource}?${params}`, { signal })
  },
  detail: (id, signal) => isDemo() ? demoCall('detail', [id], signal) : request(`/api/events/${encodeURIComponent(id)}`, { signal }),
  check: (id) => isDemo() ? demoCall('check', [id]) : request(`/api/operator/events/${encodeURIComponent(id)}/check`, { method: 'POST' }),
  verdict: (id, body) => isDemo() ? demoCall('verdict', [id, body]) : request(`/api/operator/events/${encodeURIComponent(id)}/verdict`, { method: 'POST', body }),
  saveZone: (id, body) => isDemo() ? demoCall('saveZone', [id, body]) : request(id ? `/api/operator/zones/${encodeURIComponent(id)}` : '/api/operator/zones', { method: id ? 'PUT' : 'POST', body }),
}

export async function listAll(resource, query = {}, signal) {
  const items = []
  let page = 0
  let total = Infinity
  while (items.length < total) {
    const result = await api.list(resource, { ...query, page, size: 100 }, signal)
    items.push(...result.items)
    total = result.total_count
    if (!result.items.length) break
    page += 1
  }
  return items
}

// 백엔드는 상태별 목록만 제공하므로 대기 → 완료 순서로 한 목록에 이어 붙인다.
export async function listReportsCombined(page = 0, size = 20, signal) {
  const fetchPage = (status, index) => api.list('reports', { status, page: index, size }, signal)
  const [pending, reviewed] = await Promise.all([fetchPage('PENDING', 0), fetchPage('REVIEWED', 0)])
  const start = page * size
  const pendingLength = Math.min(size, Math.max(0, pending.total_count - start))
  const reviewedStart = Math.max(0, start - pending.total_count)
  const reviewedLength = Math.min(size - pendingLength, Math.max(0, reviewed.total_count - reviewedStart))

  async function slice(status, offset, length, first) {
    if (!length) return []
    const firstPage = Math.floor(offset / size)
    const lastPage = Math.floor((offset + length - 1) / size)
    const pages = await Promise.all(Array.from({ length: lastPage - firstPage + 1 }, (_, index) => {
      const number = firstPage + index
      return number === 0 ? first : fetchPage(status, number)
    }))
    return pages.flatMap((result) => result.items).slice(offset % size, offset % size + length)
  }

  const [pendingItems, reviewedItems] = await Promise.all([
    slice('PENDING', start, pendingLength, pending),
    slice('REVIEWED', reviewedStart, reviewedLength, reviewed),
  ])
  return { items: [...pendingItems, ...reviewedItems], page, size, total_count: pending.total_count + reviewed.total_count }
}
