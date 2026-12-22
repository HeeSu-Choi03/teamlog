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
  const downOut = useRef(false) // R122: 입력칸에서 끌다가 바깥에서 놓은 클릭으로 닫히지 않게
  useEffect(() => {
    opener.current = document.activeElement
    ref.current?.showModal()
    ref.current?.querySelector<HTMLElement>("[data-autofocus]")?.focus() // React autoFocus는 showModal 전에 돌아 빗나간다
    return () => {
      // R122: 클릭해도 버튼에 포커스가 안 가는 브라우저(Safari)는 opener가 body라 화면 제목으로
      const o = opener.current
      const back = o instanceof HTMLElement && o !== document.body && o.isConnected ? o : fallback?.() ?? document.querySelector<HTMLElement>("main h1")
      if (back?.tagName === "H1" && !back.hasAttribute("tabindex")) back.tabIndex = -1
      back?.focus()
    }
  }, []) // eslint-disable-line react-hooks/exhaustive-deps -- 열 때 한 번만
  return (
    <dialog ref={ref} className="sheet" aria-labelledby={label}
      onCancel={e => { e.preventDefault(); if (!busy) onClose() }}
      onMouseDown={e => { downOut.current = e.target === ref.current }}
      onClick={e => { if (e.target === ref.current && downOut.current && !busy) onClose() }}>
      <div className="sheet-body">{children}</div>
    </dialog>
  )
}
