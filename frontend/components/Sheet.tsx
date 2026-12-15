"use client"
import { useEffect, useRef } from "react"

/**
 * 아래에서 올라오는 확인 창. <dialog>.showModal()로 포커스 가두기·바깥 막기·Esc를 브라우저에 맡긴다.
 * 닫히면 연 버튼으로 포커스를 돌려주고, 그 버튼이 사라졌으면 fallback(제목 등)으로. busy인 동안은 닫히지 않는다
 */
export function Sheet({ label, onClose, busy = false, fallback, children }: {
  label: string; onClose: () => void; busy?: boolean; fallback?: () => HTMLElement | null; children: React.ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const opener = useRef<Element | null>(null)
  useEffect(() => {
    opener.current = document.activeElement
    ref.current?.showModal()
    ref.current?.querySelector<HTMLElement>("[data-autofocus]")?.focus() // React autoFocus는 showModal 전에 돌아 빗나간다
    return () => {
      const back = opener.current instanceof HTMLElement && opener.current.isConnected ? opener.current : fallback?.()
      back?.focus()
    }
  }, []) // eslint-disable-line react-hooks/exhaustive-deps -- 열 때 한 번만
  return (
    <dialog ref={ref} className="sheet" aria-labelledby={label}
      onCancel={e => { e.preventDefault(); if (!busy) onClose() }}
      onClick={e => { if (e.target === ref.current && !busy) onClose() }}>
      <div className="sheet-body">{children}</div>
    </dialog>
  )
}
