"use client"
import { Suspense, useEffect, useState } from "react"
import { useRouter, useSearchParams } from "next/navigation"
import { api, forgetLedger, safePath } from "@/lib/api"

const nextPath = () => safePath(new URLSearchParams(window.location.search).get("next"))

/** A2 로그인 + A2b 인증 코드 */
export default function Page() { return <Suspense fallback={<main id="main" className="body plain" style={{ paddingTop: 56 }}><h1>팀로그</h1></main>}><Login /></Suspense> }

function Login() {
  const router = useRouter()
  const sp = useSearchParams()
  const kakao = sp.get("kakao") // 카카오에서 취소하고 돌아온 경우
  const bye = sp.get("bye") === "1"
  const [email, setEmail] = useState("")
  const [code, setCode] = useState("")
  const [sent, setSent] = useState(false)
  const [resent, setResent] = useState(false)
  const [sentAt, setSentAt] = useState(0) // 코드를 보낸 때(10분 유효, 30초 뒤부터 다시 보내기)
  const [now, setNow] = useState(0)
  // R152: 메일 앱을 다녀오며 새로고침돼도 코드 입력 단계를 잇는다(10분 안)
  useEffect(() => {
    try {
      const s = JSON.parse(sessionStorage.getItem("loginCode") ?? "null") as { email: string; t: number } | null
      if (s && Date.now() - s.t < 600_000) { setEmail(s.email); setSentAt(s.t); setNow(Date.now()); setSent(true) } // eslint-disable-line react-hooks/set-state-in-effect
    } catch { /* 깨진 값은 무시 */ }
  }, [])
  useEffect(() => {
    if (!sent) return
    const tick = () => setNow(Date.now())
    const id = setInterval(tick, 1000)
    document.addEventListener("visibilitychange", tick) // 탭이 잠들었다 깨어나면 바로 다시 계산
    return () => { clearInterval(id); document.removeEventListener("visibilitychange", tick) }
  }, [sent])
  const left = Math.max(0, Math.ceil((sentAt + 600_000 - now) / 1000))
  const expired = sent && now > 0 && left === 0
  // R104: 확인 버튼이 사라질 때 포커스가 갈 곳을 잃지 않게 다시 보내기로
  useEffect(() => { if (expired && document.activeElement === document.body) document.getElementById("resend")?.focus() }, [expired])
  const canResend = now - sentAt >= 30_000 || now < sentAt // 기기 시계를 되돌려도 다시 보내기가 막히지 않게
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)

  async function send(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setErr(null)
    try { await api("/auth/email/start", { body: { email } }); const t = Date.now(); sessionStorage.setItem("loginCode", JSON.stringify({ email, t })); setResent(sent); setSentAt(t); setNow(t); setSent(true); setCode(""); requestAnimationFrame(() => document.getElementById("code")?.focus()) } catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }
  async function verify(e: React.FormEvent) {
    e.preventDefault(); if (expired || Date.now() >= sentAt + 600_000) { setNow(Date.now()); return } /* CR#97: 타이머가 아직 안 돌았어도 누른 때 기준으로 */ setBusy(true); setErr(null)
    try { await api("/auth/email/verify", { body: { email, code } }); sessionStorage.removeItem("next"); sessionStorage.removeItem("loginCode"); forgetLedger(); router.replace(nextPath()) } catch (x) { setErr((x as Error).message); setBusy(false) } // R91: 이동하는 동안 확인을 다시 열지 않는다
  }

  return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>팀로그</h1>
      <p className="sub">단톡과 회의에서 바뀐 결정을 한곳에 모아요</p>
      {bye && !sent && <p className="info mt" role="status">탈퇴했어요. 계정의 메일과 로그인 정보를 지웠어요</p>}
      {kakao && !sent && <p className="info mt" role="status">{kakao === "cancel" ? "카카오 로그인을 취소했어요. 다시 하거나 메일로 시작할 수 있어요" : kakao === "off" ? "카카오 로그인은 준비 중이에요. 메일로 시작해 주세요" : "카카오 로그인을 마치지 못했어요. 다시 해 주세요"}</p>}
      {!sent ? (
        <>
          <a className="btn block mt2 kakao" href="/api/auth/kakao" onClick={e => { forgetLedger(); sessionStorage.setItem("next", nextPath()); e.currentTarget.href = `/api/auth/kakao?next=${encodeURIComponent(nextPath())}` }}>카카오로 시작하기</a>
          <form onSubmit={send}>
            <div className="field">
              <label htmlFor="email">메일로 시작하기</label>
              <input id="email" className="input" type="email" inputMode="email" autoComplete="email" required value={email} onChange={e => setEmail(e.target.value)} placeholder="name@example.com" />
            </div>
            {err && <p className="err" role="alert">{err}</p>}
            <button className="btn primary block mt" disabled={busy || !email}>인증 코드 받기</button>
          </form>
        </>
      ) : (
        <form onSubmit={verify}>
          <div className="field">
            <label htmlFor="code">{email} 주소로 보낸 6자리 코드</label>
            <input id="code" className="input code6" inputMode="numeric" autoComplete="one-time-code" maxLength={6} required value={code} onChange={e => setCode(e.target.value.replace(/\D/g, ""))} />
            {!expired && <p className="help">{`${Math.floor(left / 60)}분 ${String(left % 60).padStart(2, "0")}초 남았어요`}</p>}
            <div role="status">
              {expired && <p className="help">시간이 지났어요. 코드를 다시 받아 주세요</p>}
              {resent && !expired && <p className="help">새 코드를 보냈어요. 가장 최근 메일의 코드를 넣어 주세요</p>}
            </div>
            <p className="help">메일이 안 보이면 스팸함도 확인해 주세요</p>
          </div>
          {err && <p className="err" role="alert">{err}</p>}
          {!expired && <button className="btn primary block mt" disabled={busy || code.length !== 6}>코드 확인하기</button>}
          <button id="resend" type="button" className={`btn block mt${expired ? " primary" : ""}`} disabled={busy || !canResend} onClick={send}>{canResend ? "코드 다시 보내기" : `${Math.ceil((30_000 - (now - sentAt)) / 1000)}초 뒤 다시 보낼 수 있어요`}</button>
          <button type="button" className="btn ghost block mt" onClick={() => { sessionStorage.removeItem("loginCode"); setSent(false); setCode(""); setErr(null); setResent(false) }}>메일 주소 바꾸기</button>
        </form>
      )}
      <p className="help mt2"><a href="/request" style={{ textDecoration: "underline" }}>가입 없이 내 정보 열람·삭제 요청</a></p>
    </main>
  )
}
