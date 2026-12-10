"use client"
import { useCallback, useEffect, useState } from "react"

/** 짧은 알림 한 줄. 화면 읽기 프로그램이 읽도록 role=status */
export function useToast() {
  const [msg, setMsg] = useState<string | null>(null)
  useEffect(() => { if (!msg) return; const t = setTimeout(() => setMsg(null), 3200); return () => clearTimeout(t) }, [msg])
  const view = msg ? <div className="toast" role="status">{msg}</div> : null
  return { toast: useCallback((m: string) => setMsg(m), []), view }
}
