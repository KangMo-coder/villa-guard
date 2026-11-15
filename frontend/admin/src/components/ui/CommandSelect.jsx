import { Command } from 'cmdk'
import { useEffect, useId, useRef, useState } from 'react'

export function CommandSelect({ label, description, value, options, onChange, placeholder, count, search, onSearchChange, onListScroll, loadingMore, hasMore, moreError, onRetryMore, headerAction }) {
  const [open, setOpen] = useState(false)
  const root = useRef(null)
  const trigger = useRef(null)
  const titleId = useId()
  const menuId = useId()
  const selected = options.find((option) => option.value === value)

  useEffect(() => {
    if (!open) return
    function closeOutside(event) {
      if (!root.current?.contains(event.target)) { setOpen(false); onSearchChange?.('') }
    }
    document.addEventListener('pointerdown', closeOutside)
    document.addEventListener('focusin', closeOutside)
    return () => {
      document.removeEventListener('pointerdown', closeOutside)
      document.removeEventListener('focusin', closeOutside)
    }
  }, [open, onSearchChange])

  function closeAndFocus() {
    setOpen(false)
    onSearchChange?.('')
    trigger.current?.focus()
  }

  return <section className="panel command-selector" ref={root}>
    <div className="command-selector-heading"><div><div className="command-selector-title-row"><span id={titleId}>{label}</span>{count != null && <span className="count">{count}</span>}</div><p>{description}</p></div>{headerAction}</div>
    <button ref={trigger} type="button" className="command-trigger" aria-label={`${label}: ${selected?.label || placeholder}`} aria-haspopup="dialog" aria-expanded={open} aria-controls={open ? menuId : undefined} onClick={() => { if (open) onSearchChange?.(''); setOpen((shown) => !shown) }} onKeyDown={(event) => { if (event.key === 'ArrowDown' && !open) { event.preventDefault(); setOpen(true) } }}>
      <span>{selected?.label || placeholder}</span><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="m7 10 5 5 5-5" /></svg>
    </button>
    {open && <div className="command-popover" id={menuId} role="dialog" aria-labelledby={titleId} onKeyDown={(event) => { if (event.key === 'Escape') { event.stopPropagation(); closeAndFocus() } }}>
      <Command label={`${label} 검색`}>
        <div className="command-search"><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" aria-hidden="true"><circle cx="11" cy="11" r="7" /><path d="m16 16 4 4" /></svg><Command.Input autoFocus placeholder={`${label} 검색...`} value={search} onValueChange={onSearchChange} /></div>
        <Command.List onScroll={onListScroll}><Command.Empty>{search && (loadingMore || hasMore) && !moreError ? '검색 중…' : '검색 결과가 없습니다.'}</Command.Empty><Command.Group heading={label}>
          {options.map((option) => <Command.Item key={option.value || '__new'} value={`${option.label} ${option.description || ''} ${option.value}`} onSelect={() => { onChange(option.value); closeAndFocus() }}>
            <span className="command-option"><strong>{option.label}</strong>{option.description && <small>{option.description}</small>}</span>{option.value === value && <span className="command-check" aria-label="선택됨">✓</span>}
          </Command.Item>)}
        </Command.Group>{loadingMore && <div className="list-more-status" role="status">이벤트를 더 불러오는 중…</div>}</Command.List>
        {moreError && <div className="list-more-status" role="alert"><p>{moreError}</p><button type="button" onClick={onRetryMore}>다시 시도</button></div>}
      </Command>
    </div>}
  </section>
}
