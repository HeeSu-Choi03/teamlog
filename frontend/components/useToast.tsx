"use client"
import { useCallback, useEffect, useState } from "react"

/** 짧은 알림 한 줄. 화면 읽기 프로그램이 읽도록 role=status */
export function useToast() {
  const [msg, setMsg] = useState<string | null>(null)
  useEffect(() => { if (!msg) return; const t = setTimeout(() => setMsg(null), 5000); return () => clearTimeout(t) }, [msg])
  // 알림 영역은 처음부터 두고 안의 글만 바꾼다(새로 끼운 영역은 첫 알림을 못 읽는 화면 읽기 프로그램이 있어서)
  const view = <div role="status">{msg && <div className="toast">{msg}</div>}</div>
  return { toast: useCallback((m: string) => setMsg(m), []), view }
}
