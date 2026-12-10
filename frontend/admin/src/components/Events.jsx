import { useCallback, useEffect, useRef, useState } from 'react'
import { Dialog } from '@base-ui/react/dialog'
import { api, listAll, listReportsCombined } from '../api/client'
import { date, dateBoundary, errorMessage, label, unitNames } from '../utils'
import { EventFilterDrawer } from './EventFilterDrawer'
import { NativeSelect } from './ui/NativeSelect'

const EVENT_PAGE_SIZE = 8
const REPORT_PAGE_SIZE = 20
const EVENT_DESKTOP_MEDIA = '(min-width: 1001px)'

const initialFilters = { from: '', to: '', zone_type: '', unit_id: '', level: '', action: '', viewed: '' }
function LevelBadge({ level }) {
  const style = level === 'CAUTION' ? 'level-caution' : level === 'SUSPECT' ? 'level-suspect' : 'neutral'
  return <span className={`badge ${style}`}>{label(level)}</span>
}

function EventDetail({ id, onChange, onLinkNotFound }) {
  const [detail, setDetail] = useState(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [verdict, setVerdict] = useState('FALSE_POSITIVE')
  const [note, setNote] = useState('')
  const [reload, setReload] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    api.detail(id, controller.signal).then((result) => { setDetail(result); onChange(result) }).catch((e) => {
      if (controller.signal.aborted || e.name === 'AbortError') return
      if (e.status === 404 && onLinkNotFound) {
        onLinkNotFound()
        return
      }
      setError(errorMessage(e))
    })
    return () => controller.abort()
  }, [id, reload, onChange, onLinkNotFound])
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
  if (!detail) {
    return (
      <div className="empty event-detail-state">
        <p>{error || "이벤트를 불러오는 중…"}</p>

        {error && (
          <button
            type="button"
            className="primary event-detail-retry"
            onClick={() => {
              setError("");
              setReload((n) => n + 1);
            }}
          >
            다시 시도
          </button>
        )}
      </div>
    );
  }
  return <div className="detail"><div className="detail-heading"><div><p className="eyebrow">EVENT DETAIL</p><h2>이벤트 상세</h2><p className="detail-location">{detail.zone_name}</p><p className="muted mono">{detail.event_id}</p></div><LevelBadge level={detail.level} /></div>
    <div className="detail-section-title"><h3>감지 영상</h3><span>{label(detail.clip_status)}</span></div><div className="video-box">{detail.clip_status === 'READY' && detail.clip_url ? <video controls preload="metadata" src={detail.clip_url}>브라우저에서 영상을 지원하지 않습니다.</video> : <div><span className="video-icon">▷</span><p>{label(detail.clip_status)}</p></div>}</div>
    <div className="detail-section-title detail-info-title"><h3>감지 정보</h3></div><div className="detail-grid"><div><span>감지 시각</span><strong>{date(detail.started_at)}</strong></div><div><span>영역</span><strong>{label(detail.zone_type)} · {unitNames(detail.units)}</strong></div><div><span>감지 행동</span><strong>{label(detail.action)}</strong></div><div><span>이벤트 상태</span><strong>{label(detail.status)}</strong></div><div><span>모델 신뢰도</span><strong>{detail.confidence == null ? '—' : `${(detail.confidence * 100).toFixed(1)}%`}</strong></div><div><span>주민 응답</span><strong>{detail.current_response ? label(detail.current_response.response) : '미응답'}</strong></div></div>
    <div className="check-row"><div><strong>운영자 확인</strong><p className="muted">{detail.operator_checked_at ? `확인 완료 · ${date(detail.operator_checked_at)}` : '아직 확인 처리하지 않았습니다.'}</p></div><button disabled={busy || !!detail.operator_checked_at} onClick={check}>{detail.operator_checked_at ? '확인 완료' : '확인 처리'}</button></div>
    {detail.report && (
      <section className="subsection">
        <header className="subsection-header">
          <h3>주민 신고 내용</h3>
          <span className={`report-review-status ${detail.report.status === 'REVIEWED' ? 'reviewed' : ''}`}>
            {label(detail.report.status)}
          </span>
        </header>
        <dl className="report-fields">
          <div><dt>신고 사유</dt><dd>{label(detail.report.reason)}</dd></div>
          <div><dt>상세 내용</dt><dd>{detail.report.detail || '입력한 내용 없음'}</dd></div>
          <div><dt>학습 활용 동의</dt><dd>{detail.report.training_consent ? '동의' : '미동의'}</dd></div>
          <div><dt>신고 접수</dt><dd>{date(detail.report.created_at)}</dd></div>
        </dl>
      </section>
    )}
    <section className="subsection">
      <header className="subsection-header">
        <h3>운영자 판정</h3>
        {detail.verdict && <span className="badge green">{label(detail.verdict.verdict)}</span>}
      </header>
      {detail.verdict ? (
        <>
          <dl className="report-fields">
            <div><dt>판정 근거</dt><dd>{detail.verdict.note}</dd></div>
            <div><dt>판정 시각</dt><dd>{date(detail.verdict.created_at)}</dd></div>
          </dl>
          <p className="verdict-footnote">저장된 판정은 변경할 수 없습니다.</p>
        </>
      ) : (
        <form className="verdict-form" onSubmit={submit}>
          <p className="verdict-footnote">판정은 이벤트당 한 번만 저장할 수 있습니다.</p>
          <label>
            판정 선택
            <NativeSelect name="verdict" value={verdict} onChange={(e) => setVerdict(e.target.value)} required>
              <option value="FALSE_POSITIVE">오탐 확정</option>
              <option value="TRUE_POSITIVE">정탐</option>
              <option value="INCONCLUSIVE">판단 불가</option>
            </NativeSelect>
          </label>
          <div className="verdict-note">
            <label>
              판정 근거
              <textarea value={note} onChange={(e) => setNote(e.target.value)} placeholder="영상과 신고 내용을 확인한 근거를 입력해 주세요." required />
            </label>
            <p className="verdict-footnote">입력한 근거는 신고한 주민의 화면에도 표시됩니다.</p>
          </div>
          <div className="verdict-form-actions">
            <button className="primary" disabled={busy}>판정 저장</button>
          </div>
        </form>
      )}
    </section>
    {error && <p className="error" role="alert">{error}</p>}
  </div>
}

const quickFilters = [
  { value: 'all', label: '전체' },
  { value: 'unchecked', label: '확인 전' },
  { value: 'suspicious', label: '주민 의심 응답' },
]

const eventDateFormat = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})
const eventYearFormat = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', year: 'numeric' })

function compactEventDate(value) {
  if (!value) return '—'
  const parts = Object.fromEntries(eventDateFormat.formatToParts(new Date(value)).map(({ type, value }) => [type, value]))
  const year = eventYearFormat.formatToParts().find(({ type }) => type === 'year').value
  return `${parts.year === year ? '' : parts.year + '.'}${parts.month}.${parts.day} ${parts.hour}:${parts.minute}`
}

function EventRow({ item, selected, onSelect }) {
  const checked = Boolean(item.operator_checked_at)
  const units = (item.units || []).filter((unit) => unit.name && !item.zone_name.includes(unit.name))

  return (
    <button
      type="button"
      className={`list-item event-row${selected ? ' selected' : ''}`}
      aria-pressed={selected}
      aria-controls="operator-event-detail"
      onClick={onSelect}
    >
      <span className="event-row-main">
        <span className="event-row-summary">
          <LevelBadge level={item.level} />
          <time dateTime={item.started_at} title={date(item.started_at)}>{compactEventDate(item.started_at)}</time>
        </span>
        <span className="event-row-location">
          <strong>{item.zone_name}</strong>
          {units.length > 0 && <span className="event-row-units">{unitNames(units)}</span>}
        </span>
      </span>
      <span className="event-row-operator">
        <span className={`operator-status ${checked ? 'operator-checked' : 'operator-unchecked'}`}>
          {checked && <span className="operator-checkmark" aria-hidden="true">✓</span>}
          {checked ? '확인됨' : '확인 전'}
        </span>
        <span>{item.viewed ? '내 열람 완료' : '내 미열람'}</span>
      </span>
      <span className="event-row-chevron" aria-hidden="true" />
    </button>
  )
}

function ReportRow({ item, onSelect }) {
  return (
    <button type="button" className="list-item" onClick={onSelect}>
      <div className="item-top">
        <LevelBadge level={item.level} />
        <span className="muted">{date(item.created_at)}</span>
      </div>
      <strong>{item.zone_name}</strong>
      <p>{label(item.action)} · {unitNames(item.units)}</p>
      <div className="item-meta">
        <span>{label(item.reason)}</span>
        <span className={`report-review-status ${item.status === 'REVIEWED' ? 'reviewed' : ''}`}>
          {label(item.status)}
        </span>
      </div>
    </button>
  )
}

export default function Events({ mode, eventId = null, onLinkNotFound }) {
  const reports = mode === 'reports'
  const [applied, setApplied] = useState(initialFilters)
  const [quick, setQuick] = useState('all')
  const filterAllPages = quick !== 'all'
  const [units, setUnits] = useState([])
  const [page, setPage] = useState(0)
  const [data, setData] = useState(null)
  const [eventIndex, setEventIndex] = useState(null)
  const [indexError, setIndexError] = useState('')
  const [indexRevision, setIndexRevision] = useState(0)
  const indexChanges = useRef(null)
  const [selected, setSelected] = useState(eventId)
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(true)
  const [loadingMore, setLoadingMore] = useState(false)
  const [moreError, setMoreError] = useState('')
  const autoSelect = useRef(!reports && !eventId)
  const moreLock = useRef(false)
  const selectedReportStatus = useRef(null)
  const detailPanel = useRef(null)
  const listPanel = useRef(null)
  const selectedRow = useRef(null)
  const [revision, setRevision] = useState(0)

  const refreshIndex = useCallback(() => {
    setEventIndex(null)
    setIndexError('')
    setIndexRevision((current) => current + 1)
  }, [])

  const refresh = useCallback(() => {
    moreLock.current = false
    setLoading(true)
    setLoadingMore(false)
    setMoreError('')
    setError('')
    setData(null)
    setPage(0)
    setRevision((current) => current + 1)
  }, [])

  const syncDetail = useCallback((detail) => {
    if (reports && detail.report?.status !== selectedReportStatus.current) {
      selectedReportStatus.current = detail.report?.status
      refresh()
      return
    }
    if (!reports && applied.viewed === 'false') {
      refresh()
      refreshIndex()
      return
    }
    const changes = {
      viewed: true,
      confirmed: detail.confirmed,
      response: detail.current_response?.response || null,
      report_status: detail.report_status,
      verdict: detail.verdict?.verdict || null,
      operator_checked_at: detail.operator_checked_at,
    }
    const updateItem = (item) => item.event_id === detail.event_id ? {
      ...item,
      ...changes,
      status: reports ? detail.report?.status : item.status,
    } : item
    if (!reports) {
      indexChanges.current?.set(detail.event_id, changes)
      setEventIndex((current) => current?.map(updateItem) ?? null)
    }
    setData((current) => current && {
      ...current,
      items: current.items.map(updateItem),
    })
  }, [reports, applied.viewed, refresh, refreshIndex])

  useEffect(() => {
    if (reports) return
    const controller = new AbortController()
    listAll('units', {}, controller.signal).then(setUnits).catch((error) => {
      if (error.name !== 'AbortError') setError(errorMessage(error))
    })
    return () => controller.abort()
  }, [reports])

  useEffect(() => {
    if (reports) return
    const controller = new AbortController()
    const changes = new Map()
    indexChanges.current = changes
    // 상태 조건과 집계는 목록 API에 없어 두 빠른 필터가 같은 조회 결과를 공유한다.
    const query = { ...applied, from: dateBoundary(applied.from), to: dateBoundary(applied.to, true) }
    listAll('events', query, controller.signal).then((items) => {
      if (!controller.signal.aborted) {
        setEventIndex(items.map((item) => ({ ...item, ...changes.get(item.event_id) })))
      }
    }).catch((error) => {
      if (!controller.signal.aborted) setIndexError(errorMessage(error))
    }).finally(() => {
      if (indexChanges.current === changes) indexChanges.current = null
    })
    return () => controller.abort()
  }, [reports, applied, indexRevision])

  useEffect(() => {
    if (filterAllPages) return
    const controller = new AbortController()
    const { signal } = controller
    const query = { ...applied, from: dateBoundary(applied.from), to: dateBoundary(applied.to, true) }
    const request = reports
      ? listReportsCombined(page, REPORT_PAGE_SIZE, signal)
      : api.list('events', { ...query, page, size: EVENT_PAGE_SIZE }, signal)

    request.then((result) => {
      if (signal.aborted) return
      if (!reports) {
        if (page > 0 && result.items.length === 0) {
          setPage(Math.max(0, Math.ceil(result.total_count / EVENT_PAGE_SIZE) - 1))
          return
        }
        setData(result)
        if (autoSelect.current) {
          autoSelect.current = false
          if (applied.viewed !== 'false' && window.matchMedia(EVENT_DESKTOP_MEDIA).matches) {
            setSelected(result.items[0]?.event_id ?? null)
          }
        }
        return
      }
      setData((current) => {
        const hasMore = result.items.length > 0 && (page + 1) * result.size < result.total_count
        if (page === 0 || !current) return { ...result, hasMore }
        const known = new Set(current.items.map((item) => item.event_id))
        return { ...result, hasMore, items: [...current.items, ...result.items.filter((item) => !known.has(item.event_id))] }
      })
    }).catch((error) => {
      if (signal.aborted || error.name === 'AbortError') return
      if (reports && page > 0) setMoreError(errorMessage(error))
      else setError(errorMessage(error))
    }).finally(() => {
      if (!signal.aborted) {
        moreLock.current = false
        setLoading(false)
        setLoadingMore(false)
      }
    })
    return () => controller.abort()
  }, [reports, applied, filterAllPages, page, revision])

  useEffect(() => {
    const panel = detailPanel.current
    if (!selected || !panel) return
    panel.scrollTop = 0
    const bounds = panel.getBoundingClientRect()
    if (!window.matchMedia(EVENT_DESKTOP_MEDIA).matches || bounds.bottom <= 0 || bounds.top >= window.innerHeight) {
      panel.focus({ preventScroll: true })
      panel.scrollIntoView({ block: 'start' })
    }
  }, [selected])

  function apply(filters) {
    autoSelect.current = false
    setSelected(null)
    setApplied(filters)
    refresh()
    refreshIndex()
  }

  function changeQuick(value) {
    if (quick === value) return
    autoSelect.current = false
    setPage(0)
    setSelected(null)
    setQuick(value)
    if (value === 'all') refresh()
  }

  function loadMore() {
    if (loading || loadingMore || moreError || moreLock.current || !data?.hasMore) return
    moreLock.current = true
    setLoadingMore(true)
    setPage((current) => current + 1)
  }

  function scrollReports(event) {
    const element = event.currentTarget
    if (element.scrollTop + element.clientHeight >= element.scrollHeight - 48) loadMore()
  }

  function retryMore() {
    setMoreError('')
    setLoadingMore(true)
    moreLock.current = true
    setRevision((current) => current + 1)
  }

  function selectEvent(item, event) {
    selectedRow.current = event.currentTarget
    setSelected(item.event_id)
  }

  function closeDetail() {
    setSelected(null)
    const focusTarget = selectedRow.current?.isConnected ? selectedRow.current : listPanel.current
    focusTarget?.focus()
  }

  const unchecked = eventIndex?.filter((item) => !item.operator_checked_at)
  const suspicious = eventIndex?.filter((item) => item.response === 'SUSPICIOUS')
  const totals = { all: eventIndex?.length ?? data?.total_count, unchecked: unchecked?.length, suspicious: suspicious?.length }
  const filteredItems = quick === 'unchecked' ? unchecked : suspicious
  const matchedTotal = totals[quick] ?? 0
  const pageCount = Math.max(1, Math.ceil(matchedTotal / EVENT_PAGE_SIZE))
  const currentPage = Math.min(page, pageCount - 1)
  const items = filterAllPages
    ? filteredItems?.slice(currentPage * EVENT_PAGE_SIZE, (currentPage + 1) * EVENT_PAGE_SIZE) ?? []
    : data?.items ?? []
  const listLoading = filterAllPages ? !eventIndex && !indexError : loading
  const listError = filterAllPages ? indexError : error
  const listReady = filterAllPages ? Boolean(eventIndex) : Boolean(data)

  function changePage(nextPage) {
    setSelected(null)
    selectedRow.current = null
    setError('')
    if (!filterAllPages) {
      setLoading(true)
      setData(null)
    }
    setPage(nextPage)
    listPanel.current?.focus()
  }

  function retryEventList() {
    if (filterAllPages) {
      refreshIndex()
      return
    }
    setError('')
    setLoading(true)
    setRevision((current) => current + 1)
  }

  return (
    <div className="event-content">
      <div className="page-heading">
        <div>
          <p className="eyebrow">{reports ? 'REPORT REVIEW' : 'EVENT MONITORING'}</p>
          <h1>{reports ? '오탐 신고 검토' : '침입 이벤트 조회'}</h1>
          <p>{reports ? '주민이 접수한 신고와 영상을 확인하고 판정합니다.' : '세대 전용과 공용 영역의 이벤트를 확인합니다.'}</p>
        </div>
      </div>
      {listError && <p className="error" role="alert">{listError}</p>}
      <div className={reports ? undefined : 'event-workspace'}>
        <section
          ref={listPanel}
          tabIndex={reports ? undefined : -1}
          className={reports ? 'panel list-panel event-list-panel report-list-panel' : 'panel event-list-panel event-browser'}
        >
          {reports ? (
            <div className="panel-heading">
              <h2>신고 목록 <span className="count">{matchedTotal}</span></h2>
            </div>
          ) : (
            <header className="event-browser-header">
              <div className="panel-heading">
                <h2>이벤트 목록</h2>
                <EventFilterDrawer applied={applied} units={units} onApply={apply} />
              </div>
              <div className="event-quick-filters" role="group" aria-label="이벤트 상태">
                {quickFilters.map(({ value, label }) => (
                  <button key={value} type="button" aria-pressed={quick === value} onClick={() => changeQuick(value)}>
                    {label} <span className="quick-filter-count">{totals[value] ?? '—'}</span>
                  </button>
                ))}
              </div>
            </header>
          )}
          {listLoading ? <div className="empty" role="status">불러오는 중…</div> : items.length === 0 ? (
            <div className="empty">
              {listError ? '목록을 불러오지 못했습니다.' : reports ? '해당하는 신고가 없습니다.' : '해당하는 이벤트가 없습니다.'}
              {!reports && listError && <div className="list-more-status"><button type="button" onClick={retryEventList}>다시 시도</button></div>}
            </div>
          ) : (
            <div
              className="list"
              onScroll={reports ? scrollReports : undefined}
              tabIndex={reports ? 0 : undefined}
              role="region"
              aria-label={reports ? '신고 목록' : '이벤트 목록'}
            >
              {items.map((item) => reports ? (
                <ReportRow key={item.event_id} item={item} onSelect={() => { selectedReportStatus.current = item.status; setSelected(item.event_id) }} />
              ) : (
                <EventRow key={item.event_id} item={item} selected={selected === item.event_id} onSelect={(event) => selectEvent(item, event)} />
              ))}
              {reports && loadingMore && <div className="list-more-status" role="status">더 불러오는 중…</div>}
              {reports && moreError && (
                <div className="list-more-status" role="alert"><p>{moreError}</p><button type="button" onClick={retryMore}>다시 시도</button></div>
              )}
            </div>
          )}
          {!reports && listReady && (
            <footer className="event-list-footer">
              <span role="status">총 {matchedTotal}건</span>
              <nav className="event-pagination" aria-label="이벤트 목록 페이지">
                <button type="button" disabled={listLoading || currentPage === 0} onClick={() => changePage(currentPage - 1)}>이전</button>
                <span aria-label={`${pageCount}페이지 중 ${currentPage + 1}페이지`}>{currentPage + 1} / {pageCount}</span>
                <button type="button" disabled={listLoading || currentPage + 1 >= pageCount} onClick={() => changePage(currentPage + 1)}>다음</button>
              </nav>
            </footer>
          )}
        </section>
        {!reports && (
          <section id="operator-event-detail" ref={detailPanel} tabIndex={-1} className={`panel event-detail-panel${selected ? ' event-detail-open' : ''}`} aria-label="이벤트 상세 패널">
            {selected ? (
              <>
                <div className="event-detail-actions"><button type="button" onClick={closeDetail}>목록으로</button></div>
                <EventDetail
                  key={selected}
                  id={selected}
                  onChange={syncDetail}
                  onLinkNotFound={selected === eventId ? onLinkNotFound : undefined}
                />
              </>
            ) : (
              <div className="empty">
                <h2>이벤트 상세</h2>
                <p>목록에서 이벤트를 선택해 주세요.</p>
              </div>
            )}
          </section>
        )}
      </div>
      {reports && (
        <Dialog.Root open={Boolean(selected)} onOpenChange={(open) => { if (!open) setSelected(null) }}>
          <Dialog.Portal>
            <Dialog.Backdrop className="event-dialog-backdrop" />
            <Dialog.Viewport className="event-dialog-viewport">
              <Dialog.Popup className="event-dialog-popup">
                <Dialog.Title className="sr-only">이벤트 상세</Dialog.Title>
                <Dialog.Description className="sr-only">선택한 이벤트의 상세 정보와 판정을 확인합니다.</Dialog.Description>
                <div className="event-dialog-toolbar">
                  <Dialog.Close className="event-dialog-close" aria-label="이벤트 상세 닫기">×</Dialog.Close>
                </div>
                <div className="event-dialog-content">
                  {selected && <EventDetail key={selected} id={selected} onChange={syncDetail} />}
                </div>
              </Dialog.Popup>
            </Dialog.Viewport>
          </Dialog.Portal>
        </Dialog.Root>
      )}
    </div>
  )
}
