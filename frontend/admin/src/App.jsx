import { useCallback, useEffect, useState } from 'react'
import { api, enterDemo, getToken, isDemo, logout, setToken } from './api/client'
import { errorMessage } from './utils'
import Events from './components/Events'
import Zones from './components/Zones'
import './App.css'

const demoEnabled = import.meta.env.DEV && import.meta.env.VITE_ENABLE_DEMO !== 'false'

function Brand({ showSubtitle = false }) {
  return <div className="brand"><img className="brand-mark" src={`${import.meta.env.BASE_URL}favicon.svg`} width="32" height="32" alt="" /><span>VILLA-GUARD{showSubtitle && <small>서비스 운영자 웹</small>}</span></div>
}

function Login({ onLogin, notice }) {
  const [id, setId] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function submit(event) {
    event.preventDefault(); setBusy(true); setError('')
    try {
      const result = await api.login(id.trim(), password)
      if (result.user.role !== 'OPERATOR') throw new Error('운영자 계정으로 로그인해 주세요.')
      setToken(result.access_token); onLogin(result.user)
    } catch (e) { setError(errorMessage(e)) } finally { setBusy(false) }
  }
  return <main className="login-page"><div className="login-intro"><Brand /><div><p className="eyebrow">VILLA GUARD · OPERATOR</p><h1>안전한 일상을 위한<br />운영의 시작</h1><p>감시영역을 설정하고, 이벤트와 신고를 한곳에서 관리합니다.</p></div><p className="login-foot">문앞지킴 서비스 운영자 전용</p></div><div className="login-form-wrap"><form className="login-form" onSubmit={submit}><p className="eyebrow">WELCOME BACK</p><h2>운영자 로그인</h2><p className="muted">발급받은 운영자 계정으로 로그인해 주세요.</p>{notice && <p className="notice">{notice}</p>}<label>아이디<input autoComplete="username" value={id} onChange={(e) => setId(e.target.value)} required /></label><label>비밀번호<input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required /></label>{error && <p className="error" role="alert">{error}</p>}<button className="primary wide" disabled={busy}>{busy ? '로그인 중…' : '로그인'}</button>{demoEnabled && <><div className="login-divider"><span>또는</span></div><button type="button" className="demo-login wide" disabled={busy} onClick={() => onLogin(enterDemo())}>데모로 둘러보기</button><p className="demo-login-hint">계정이나 서버 연결 없이 샘플 데이터로 체험합니다.</p></>}</form></div></main>
}

export default function App() {
  const [user, setUser] = useState(null)
  const [checking, setChecking] = useState(Boolean(getToken()))
  const [checkError, setCheckError] = useState('')
  const [checkAttempt, setCheckAttempt] = useState(0)
  const [notice, setNotice] = useState('')
  const [eventId, setEventId] = useState(() => new URLSearchParams(window.location.search).get('event'))
  const [page, setPage] = useState(() => {
    if (eventId) return 'events'
    return sessionStorage.getItem('adminPage') || 'reports'
  })
  useEffect(() => {
    sessionStorage.setItem('adminPage', page)
  }, [page])
  useEffect(() => {
    if (!user) return
    const url = new URL(window.location.href)
    if (!url.searchParams.has('event')) return
    url.searchParams.delete('event')
    window.history.replaceState(window.history.state, '', url)
  }, [user])
  const goToReports = useCallback(() => {
    setEventId(null)
    setPage('reports')
  }, [])
  useEffect(() => {
    function expired() { setEventId(null); setPage('reports'); setUser(null); setNotice('로그인이 만료되었습니다. 다시 로그인해 주세요.') }
    window.addEventListener('villa-guard:expired', expired)
    return () => window.removeEventListener('villa-guard:expired', expired)
  }, [])
  useEffect(() => {
    if (!getToken()) return
    const controller = new AbortController()
    api.me(controller.signal).then((result) => {
      if (!demoEnabled && isDemo()) { logout(); setNotice('데모를 종료했습니다. 운영자 계정으로 로그인해 주세요.') }
      else if (result.role !== 'OPERATOR') { setToken(null); setNotice('운영자 계정으로 로그인해 주세요.') }
      else setUser(result)
    }).catch((error) => {
      if (controller.signal.aborted || error.name === 'AbortError') return
      if (error.status === 401) setNotice('로그인이 만료되었습니다. 다시 로그인해 주세요.')
      else setCheckError(errorMessage(error))
    }).finally(() => { if (!controller.signal.aborted) setChecking(false) })
    return () => controller.abort()
  }, [checkAttempt])
  if (checking) return <div className="center-state">계정 확인 중…</div>
  if (checkError) return <main className="center-state"><div className="connection-state" role="alert"><p>{checkError}</p><button className="primary" onClick={() => { setCheckError(''); setChecking(true); setCheckAttempt((attempt) => attempt + 1) }}>다시 시도</button></div></main>
  if (!user) return <Login notice={notice} onLogin={(value) => { setNotice(''); setUser(value) }} />
  const menu = [['zones', '▧', '감시영역 · 세대 매핑'], ['events', '◉', '침입 이벤트'], ['reports', '▤', '오탐 신고']]
  return <div className="shell"><aside className="sidebar"><Brand showSubtitle /><div className="sidebar-label">관리 메뉴</div><nav aria-label="운영 메뉴">{menu.map(([key, icon, title]) => <button key={key} className={page === key ? 'nav-item active' : 'nav-item'} onClick={() => { setEventId(null); setPage(key) }}><span aria-hidden="true">{icon}</span>{title}</button>)}</nav><div className="sidebar-bottom"><div className="user-icon">운</div><div><strong>서비스 운영자</strong><small>{user.login_id || `계정 ${user.user_id}`}</small></div><button className="logout" onClick={() => { setEventId(null); setPage('reports'); logout(); setUser(null); setNotice('') }}>로그아웃</button></div></aside><main className="main"><header className="topbar"><span>운영자 워크스페이스</span><span className="top-status"><i /> {isDemo() ? '데모 모드' : '운영자 계정'}</span></header><div className="content">{isDemo() && <div className="demo-banner" role="status"><strong>데모 모드</strong> 샘플 데이터로 체험 중입니다. 변경 사항은 현재 탭에만 저장되며 로그아웃하면 초기화됩니다.</div>}{page === 'zones' ? <Zones /> : <Events key={page} mode={page} eventId={page === 'events' ? eventId : null} onLinkNotFound={goToReports} />}</div></main></div>
}
