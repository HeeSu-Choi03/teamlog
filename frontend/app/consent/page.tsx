"use client"
import { useEffect, useState } from "react"
import { useRouter } from "next/navigation"
import { api, safePath } from "@/lib/api"
import { Icon } from "@/components/Icon"

const REQUIRED = [
  ["age14", "만 14세 이상이에요", null],
  ["terms", "이용약관", null],
  ["privacy", "개인정보 수집·이용", "메일이나 카카오 회원번호, 이름, 올린 대화"],
  ["overseas", "개인정보 국외 이전", "올린 대화를 정리할 때 해외 서버의 AI 서비스가 처리해요"],
] as const

function Check({ on, onClick, children }: { on: boolean; onClick: () => void; children: React.ReactNode }) {
  return (
    <button type="button" className="check" role="checkbox" aria-checked={on} onClick={onClick}>
      <span className={`box${on ? " on" : ""}`} aria-hidden><span>{on && <Icon n="check" />}</span></span>
      <span>{children}</span>
    </button>
  )
}

/** A3 약관 동의: 필수 넷 + 선택 하나. 동의 전에는 팀 기능을 쓸 수 없다(백엔드 428) */
export default function Consent() {
  const router = useRouter()
  const [on, setOn] = useState<Record<string, boolean>>({})
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const ready = REQUIRED.every(([k]) => on[k])
  const all = ready && !!on.marketing
  const flip = (k: string) => setOn(o => ({ ...o, [k]: !o[k] }))
  const next = () => { const n = safePath(new URLSearchParams(window.location.search).get("next")); return n.startsWith("/consent") ? "/" : n }
  // 이미 동의했으면 바로 원래 가려던 곳으로
  useEffect(() => { api<{ agreed: boolean }>("/auth/me").then(m => { if (m.agreed) router.replace(next()) }).catch(() => {}) }, [router])

  async function agree() {
    if (!ready || busy) return
    setBusy(true); setErr(null)
    try {
      await api("/auth/consent", { body: on })
      router.replace(next())
    } catch (x) { setErr((x as Error).message); setBusy(false) }
  }

  return (
    <main className="body plain">
      <h1 className="mt2">시작하기 전에<br />확인해 주세요</h1>
      <div className="list mt">
        <Check on={all} onClick={() => { const v = !all; setOn({ age14: v, terms: v, privacy: v, overseas: v, marketing: v }) }}><b>모두 동의</b></Check>
        {REQUIRED.map(([k, label, sub]) => (
          <Check key={k} on={!!on[k]} onClick={() => flip(k)}>
            <span className="req">필수</span> {label}
            {sub && <span className="sub" style={{ display: "block", margin: 0 }}>{sub}</span>}
          </Check>
        ))}
        <Check on={!!on.marketing} onClick={() => flip("marketing")}><span className="opt-l">선택</span> 새 기능 소식 받기</Check>
      </div>
      {err && <p className="err" role="alert">{err}</p>}
      <div className="foot"><button className="btn primary" disabled={!ready || busy} onClick={agree}>동의하고 시작하기</button></div>
    </main>
  )
}
