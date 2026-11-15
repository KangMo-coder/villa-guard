import { useCallback, useEffect, useRef, useState } from 'react'
import { Dialog } from '@base-ui/react/dialog'
import { api, listAll, listReportsCombined } from '../api/client'
import { date, dateBoundary, errorMessage, label, unitNames } from '../utils'
import { EventFilterDrawer } from './EventFilterDrawer'
import { NativeSelect } from './ui/NativeSelect'

const initialFilters = { from: '', to: '', zone_type: '', unit_id: '', level: '', action: '', viewed: '' }
function EventDetail({ id, onChange }) {
  const [detail, setDetail] = useState(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [verdict, setVerdict] = useState('FALSE_POSITIVE')
  const [note, setNote] = useState('')
  const [reload, setReload] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    api.detail(id, controller.signal).then((result) => { setDetail(result); onChange(result) }).catch((e) => { if (e.name !== 'AbortError') setError(errorMessage(e)) })
    return () => controller.abort()
  }, [id, reload, onChange])
  async function check() {
    setBusy(true); setError('')
    try { await api.check(id); setReload((n) => n + 1) } catch (e) { setError(errorMessage(e)) } finally { setBusy(false) }
  }
  async function submit(event) {
    event.preventDefault()
    if (!verdict || !note.trim()) { setError('판정과 판정 근거를 입력해 주세요.'); return }
    if (!window.confirm('판정은 저장 후 변경할 수 없습니다. 입력한 판정을 저장할까요?')) return
    setBusy(true); setError('')
    try { await api.verdict(id, { verdict, note: note.trim() }); setReload((n) => n + 1) }
    catch (e) { setError(errorMessage(e)); if (e.status === 409) setReload((n) => n + 1) } finally { setBusy(false) }
  }
  if (!detail) return <div className="empty">{error || '이벤트를 불러오는 중…'}</div>
  return <div className="detail"><div className="detail-heading"><div><p className="eyebrow">EVENT DETAIL</p><h2>이벤트 상세</h2><p className="detail-location">{detail.zone_name}</p><p className="muted mono">{detail.event_id}</p></div><span className={`badge ${detail.level === 'SUSPECT' ? 'red' : 'amber'}`}>{label(detail.level)}</span></div>
    <div className="detail-section-title"><h3>감지 영상</h3><span>{label(detail.clip_status)}</span></div><div className="video-box">{detail.clip_status === 'READY' && detail.clip_url ? <video controls preload="metadata" src={detail.clip_url}>브라우저에서 영상을 지원하지 않습니다.</video> : <div><span className="video-icon">▷</span><p>{label(detail.clip_status)}</p></div>}</div>
    <div className="detail-section-title detail-info-title"><h3>감지 정보</h3></div><div className="detail-grid"><div><span>감지 시각</span><strong>{date(detail.started_at)}</strong></div><div><span>영역</span><strong>{label(detail.zone_type)} · {unitNames(detail.units)}</strong></div><div><span>감지 행동</span><strong>{label(detail.action)}</strong></div><div><span>이벤트 상태</span><strong>{label(detail.status)}</strong></div><div><span>모델 신뢰도</span><strong>{detail.confidence == null ? '—' : `${(detail.confidence * 100).toFixed(1)}%`}</strong></div><div><span>주민 응답</span><strong>{detail.current_response ? label(detail.current_response.response) : '미확인'}</strong></div></div>
    <div className="check-row"><div><strong>운영자 확인</strong><p className="muted">{detail.operator_checked_at ? `확인 완료 · ${date(detail.operator_checked_at)}` : '아직 확인 처리하지 않았습니다.'}</p></div><button disabled={busy || !!detail.operator_checked_at} onClick={check}>{detail.operator_checked_at ? '확인 완료' : '확인 처리'}</button></div>
    {detail.report && <section className="subsection"><h3>주민 신고 내용 <span className="badge neutral">{label(detail.report.status)}</span></h3><dl><div><dt>신고 사유</dt><dd>{label(detail.report.reason)}</dd></div><div><dt>상세 내용</dt><dd>{detail.report.detail || '입력한 내용 없음'}</dd></div><div><dt>학습 활용 동의</dt><dd>{detail.report.training_consent ? '동의' : '미동의'}</dd></div><div><dt>신고 접수</dt><dd>{date(detail.report.created_at)}</dd></div></dl></section>}
    <section className="subsection"><h3>운영자 판정</h3>{detail.verdict ? <div className="verdict-result"><span className="badge green">{label(detail.verdict.verdict)}</span><p>{detail.verdict.note}</p><small>{date(detail.verdict.created_at)} · 저장된 판정은 변경할 수 없습니다.</small></div> : <form onSubmit={submit}><p className="muted">판정은 이벤트당 한 번만 저장할 수 있습니다.</p><label className="verdict-select-label">판정 선택<NativeSelect name="verdict" value={verdict} onChange={(e) => setVerdict(e.target.value)} required><option value="FALSE_POSITIVE">오탐 확정</option><option value="TRUE_POSITIVE">정탐</option><option value="INCONCLUSIVE">판단 불가</option></NativeSelect></label><label>판정 근거<textarea value={note} onChange={(e) => setNote(e.target.value)} placeholder="영상과 신고 내용을 확인한 근거를 입력해 주세요." required /></label><p className="hint">입력한 근거는 신고한 주민의 화면에도 표시됩니다.</p><button className="primary" disabled={busy}>판정 저장</button></form>}</section>{error && <p className="error" role="alert">{error}</p>}</div>
}
export default function Events({ mode }) {
  const reports = mode === 'reports'
  const [applied, setApplied] = useState(initialFilters)
  const [units, setUnits] = useState([])
  const [page, setPage] = useState(0)
  const [data, setData] = useState(null)
  const [selected, setSelected] = useState(null)
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(true)
  const [loadingMore, setLoadingMore] = useState(false)
  const [moreError, setMoreError] = useState('')
  const moreLock = useRef(false)
  const selectedReportStatus = useRef(null)
  const [revision, setRevision] = useState(0)
  const refresh = useCallback(() => { moreLock.current = false; setLoading(true); setLoadingMore(false); setMoreError(''); setError(''); setData(null); setPage(0); setRevision((n) => n + 1) }, [])
  const syncDetail = useCallback((detail) => {
    if (reports && detail.report?.status !== selectedReportStatus.current) { selectedReportStatus.current = detail.report?.status; refresh(); return }
    if (!reports && applied.viewed === 'false') { refresh(); return }
    setData((current) => current && ({ ...current, items: current.items.map((item) => item.event_id === detail.event_id ? { ...item, viewed: true, confirmed: detail.confirmed, response: detail.current_response?.response || null, report_status: detail.report_status, status: reports ? detail.report?.status : item.status, verdict: detail.verdict?.verdict || null, operator_checked_at: detail.operator_checked_at } : item) }))
  }, [reports, applied.viewed, refresh])
  useEffect(() => { const controller = new AbortController(); listAll('units', {}, controller.signal).then(setUnits).catch((e) => { if (e.name !== 'AbortError') setError(errorMessage(e)) }); return () => controller.abort() }, [])
  useEffect(() => {
    const controller = new AbortController()
    const query = { ...applied, from: dateBoundary(applied.from), to: dateBoundary(applied.to, true), page, size: 20 }
    const request = reports ? listReportsCombined(page, 20, controller.signal) : api.list('events', query, controller.signal)
    request.then((result) => {
      setData((current) => {
        const hasMore = result.items.length > 0 && (page + 1) * result.size < result.total_count
        if (page === 0 || !current) return { ...result, hasMore }
        const known = new Set(current.items.map((item) => item.event_id))
        return { ...result, hasMore, items: [...current.items, ...result.items.filter((item) => !known.has(item.event_id))] }
      })
    }).catch((e) => {
      if (e.name === 'AbortError') return
      if (page > 0) setMoreError(errorMessage(e))
      else setError(errorMessage(e))
    }).finally(() => {
      if (!controller.signal.aborted) { moreLock.current = false; setLoading(false); setLoadingMore(false) }
    })
    return () => controller.abort()
  }, [reports, applied, page, revision])
  function apply(filters) { moreLock.current = false; setLoading(true); setLoadingMore(false); setMoreError(''); setError(''); setData(null); setPage(0); setSelected(null); setApplied(filters) }
  function loadMore(event) {
    const element = event.currentTarget
    if (loading || loadingMore || moreError || moreLock.current || !data?.hasMore || element.scrollTop + element.clientHeight < element.scrollHeight - 48) return
    moreLock.current = true; setLoadingMore(true); setPage((current) => current + 1)
  }
  function retryMore() { moreLock.current = true; setMoreError(''); setLoadingMore(true); setRevision((current) => current + 1) }
  return <><div className="page-heading"><div><p className="eyebrow">{reports ? 'REPORT REVIEW' : 'EVENT MONITORING'}</p><h1>{reports ? '오탐 신고 검토' : '침입 이벤트 조회'}</h1><p>{reports ? '주민이 접수한 신고와 영상을 확인하고 판정합니다.' : '세대 전용과 공용 영역의 이벤트를 확인합니다.'}</p></div></div>
  {error && <p className="error" role="alert">{error}</p>}
  <div className="event-selector-top"><section className={`panel list-panel event-list-panel${reports ? ' report-list-panel' : ''}`}><div className="panel-heading"><div><h2>{reports ? '신고 목록' : '이벤트 목록'} <span className="count">{data?.total_count ?? 0}</span></h2><p>{reports ? '신고를 선택해 상세 내용을 확인하세요.' : '이벤트를 선택해 상세 내용을 확인하세요.'}</p></div>{!reports && <EventFilterDrawer applied={applied} units={units} onApply={apply} />}</div>{loading ? <div className="empty">불러오는 중…</div> : !data?.items.length ? <div className="empty">{error ? '목록을 불러오지 못했습니다.' : reports ? '해당하는 신고가 없습니다.' : '해당하는 이벤트가 없습니다.'}</div> : <div className="list" onScroll={loadMore} tabIndex={0} role="region" aria-label={reports ? '신고 목록' : '이벤트 목록'}>{data.items.map((item) => <button key={item.event_id} type="button" className="list-item" onClick={() => { if (reports) selectedReportStatus.current = item.status; setSelected(item.event_id) }}><div className="item-top"><span className={`badge ${item.level === 'SUSPECT' ? 'red' : 'amber'}`}>{label(item.level)}</span><span className="muted">{date(reports ? item.created_at : item.started_at)}</span></div><strong>{item.zone_name}</strong><p>{label(item.action)} · {unitNames(item.units)}</p><div className="item-meta">{reports ? <><span>{label(item.reason)}</span><span className={`report-review-status ${item.status === 'REVIEWED' ? 'reviewed' : ''}`}>{label(item.status)}</span></> : `${item.viewed ? '열람 완료' : '미열람'} · 주민 ${item.confirmed ? label(item.response) : '미확인'} · ${item.operator_checked_at ? '운영자 확인' : '확인 전'}`}</div></button>)}{loadingMore && <div className="list-more-status" role="status">{reports ? '신고를' : '이벤트를'} 더 불러오는 중…</div>}{moreError && <div className="list-more-status" role="alert"><p>{moreError}</p><button type="button" onClick={retryMore}>다시 시도</button></div>}</div>}</section></div>
  <Dialog.Root open={Boolean(selected)} onOpenChange={(open) => { if (!open) setSelected(null) }}><Dialog.Portal><Dialog.Backdrop className="event-dialog-backdrop" /><Dialog.Viewport className="event-dialog-viewport"><Dialog.Popup className="event-dialog-popup"><Dialog.Title className="sr-only">이벤트 상세</Dialog.Title><Dialog.Description className="sr-only">선택한 이벤트의 상세 정보와 판정을 확인합니다.</Dialog.Description><div className="event-dialog-toolbar"><Dialog.Close className="event-dialog-close" aria-label="이벤트 상세 닫기">×</Dialog.Close></div><div className="event-dialog-content">{selected && <EventDetail key={selected} id={selected} onChange={syncDetail} />}</div></Dialog.Popup></Dialog.Viewport></Dialog.Portal></Dialog.Root></>
}
