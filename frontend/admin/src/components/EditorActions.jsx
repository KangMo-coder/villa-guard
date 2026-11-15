import { useEffect, useId, useRef, useState } from 'react'
import { Command } from 'cmdk'

export function EditorActions({ tool, onToolChange, onImageChange, onResetPoint }) {
  const [open, setOpen] = useState(false)
  const root = useRef(null)
  const trigger = useRef(null)
  const imageInput = useRef(null)
  const menuId = useId()

  useEffect(() => {
    if (!open) return
    function closeOutside(event) {
      if (!root.current?.contains(event.target)) setOpen(false)
    }
    document.addEventListener('pointerdown', closeOutside)
    document.addEventListener('focusin', closeOutside)
    return () => {
      document.removeEventListener('pointerdown', closeOutside)
      document.removeEventListener('focusin', closeOutside)
    }
  }, [open])

  function closeAndFocus() {
    setOpen(false)
    trigger.current?.focus()
  }

  return <div className="editor-actions" ref={root}>
    <button ref={trigger} type="button" className="editor-command-trigger" aria-haspopup="dialog" aria-expanded={open} aria-controls={open ? menuId : undefined} onClick={() => setOpen((shown) => !shown)} onKeyDown={(event) => { if (event.key === 'ArrowDown' && !open) { event.preventDefault(); setOpen(true) } }}>
      <span>편집 도구</span><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="m7 10 5 5 5-5" /></svg>
    </button>
    {open && <div id={menuId} className="editor-command-popover" role="dialog" aria-label="영역 편집 도구" onKeyDown={(event) => { if (event.key === 'Escape') { event.stopPropagation(); closeAndFocus() } }}>
      <Command label="영역 편집 도구" className="editor-command">
        <div className="editor-command-search"><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" aria-hidden="true"><circle cx="11" cy="11" r="7" /><path d="m16 16 4 4" /></svg><Command.Input autoFocus placeholder="편집 도구 검색..." /></div>
        <Command.List>
          <Command.Empty>검색 결과가 없습니다.</Command.Empty>
          <Command.Group heading="편집 도구">
            <Command.Item value="이미지 선택 불러오기" onSelect={() => { setOpen(false); imageInput.current?.click() }}><span>이미지 선택</span></Command.Item>
            <Command.Item value="영역 드래그 사각형" onSelect={() => { onToolChange('rect'); closeAndFocus() }}><span>영역 드래그</span>{tool === 'rect' && <span className="editor-command-current">선택됨</span>}</Command.Item>
            <Command.Item value="도어락 클릭 위치 지정" onSelect={() => { onToolChange('point'); closeAndFocus() }}><span>도어락 클릭</span>{tool === 'point' && <span className="editor-command-current">선택됨</span>}</Command.Item>
            <Command.Item value="도어락 초기화 삭제" onSelect={() => { onResetPoint(); closeAndFocus() }}><span>도어락 초기화</span></Command.Item>
          </Command.Group>
        </Command.List>
      </Command>
    </div>}
    <input ref={imageInput} className="sr-only" type="file" accept="image/*" onChange={onImageChange} tabIndex={-1} aria-label="원본 이미지 선택" />
  </div>
}
