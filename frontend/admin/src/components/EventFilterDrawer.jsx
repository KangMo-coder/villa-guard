import { useState } from 'react'
import { Drawer } from '@base-ui/react/drawer'
import { label } from '../utils'

const emptyFilters = { from: '', to: '', zone_type: '', unit_id: '', level: '', action: '', viewed: '' }

export function EventFilterDrawer({ applied, units, onApply }) {
  const [open, setOpen] = useState(false)
  const [draft, setDraft] = useState(applied)
  const [error, setError] = useState('')
  const activeCount = Object.values(applied).filter((value) => value !== '').length
  const field = (key) => ({ value: draft[key], onChange: (event) => { setDraft((current) => ({ ...current, [key]: event.target.value })); setError('') } })

  function changeOpen(nextOpen) {
    if (nextOpen) { setDraft({ ...applied }); setError('') }
    setOpen(nextOpen)
  }

  function submit(event) {
    event.preventDefault()
    if (draft.from && draft.to && draft.from > draft.to) { setError('시작일은 종료일보다 늦을 수 없습니다.'); return }
    onApply({ ...draft })
    setOpen(false)
  }

  return <div className="event-filter-bar"><Drawer.Root open={open} onOpenChange={changeOpen} swipeDirection="right">
    <Drawer.Trigger className="event-filter-trigger"><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M4 7h16M7 12h10M10 17h4" /></svg>필터{activeCount > 0 && <span className="event-filter-count">{activeCount}</span>}</Drawer.Trigger>
    <Drawer.Portal><Drawer.Backdrop className="filter-drawer-backdrop" /><Drawer.Viewport className="filter-drawer-viewport"><Drawer.Popup className="filter-drawer-popup"><Drawer.Content className="filter-drawer-content">
      <header className="filter-drawer-header"><div><Drawer.Title className="filter-drawer-title">이벤트 필터</Drawer.Title><Drawer.Description className="filter-drawer-description">조회할 조건을 선택해 주세요.</Drawer.Description></div><Drawer.Close className="filter-drawer-close" aria-label="필터 닫기">×</Drawer.Close></header>
      <form onSubmit={submit} className="filter-drawer-form">
        <div className="filter-drawer-body"><div className="filter-period"><label>시작일<input type="date" {...field('from')} /></label><label>종료일<input type="date" {...field('to')} /></label></div>
          <div className="filter-fields"><label>영역<select {...field('zone_type')}><option value="">전체</option><option value="PRIVATE">세대 전용</option><option value="COMMON">공용</option></select></label>
            <label>대상 세대<select {...field('unit_id')}><option value="">전체</option>{units.map((u) => <option key={u.unit_id} value={u.unit_id}>{u.name} · 건물 {u.building_id}</option>)}</select></label>
            <label>등급<select {...field('level')}><option value="">전체</option><option value="SUSPECT">침입 의심</option><option value="CAUTION">주의</option></select></label>
            <label>행동<select {...field('action')}><option value="">전체</option>{['INTRUSION_ATTEMPT', 'DOOR_TAMPERING', 'REPEATED_KNOCKING', 'LOITERING', 'WALL_CLIMBING'].map((value) => <option key={value} value={value}>{label(value)}</option>)}</select></label>
            <label>열람<select {...field('viewed')}><option value="">전체</option><option value="false">미열람</option><option value="true">열람 완료</option></select></label>
          </div>{error && <p className="error filter-drawer-error" role="alert">{error}</p>}
        </div>
        <footer className="filter-drawer-footer"><button type="button" onClick={() => { setDraft({ ...emptyFilters }); setError('') }}>초기화</button><button type="submit" className="primary">조회</button></footer>
      </form>
    </Drawer.Content></Drawer.Popup></Drawer.Viewport></Drawer.Portal>
  </Drawer.Root></div>
}
