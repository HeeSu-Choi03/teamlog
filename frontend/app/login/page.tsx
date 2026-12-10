"use client"
import { useState } from "react"
import { useRouter } from "next/navigation"

/** 로그인 뒤 돌아갈 곳: 우리 사이트 안 경로만(//나 다른 주소로 못 나가게) */
function nextPath() {
  const n = new URLSearchParams(window.location.search).get("next") ?? "/"
  return n.startsWith("/") && !n.startsWith("//") && !n.startsWith("/\\") ? n : "/"
}
import { api } from "@/lib/api"

/** A2 로그인 + A2b 인증 코드 */
export default function Login() {
  const router = useRouter()
  const [email, setEmail] = useState("")
  const [code, setCode] = useState("")
  const [sent, setSent] = useState(false)
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)

  async function send(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setErr(null)
    try { await api("/auth/email/start", { body: { email } }); setSent(true) } catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }
  async function verify(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setErr(null)
    try { await api("/auth/email/verify", { body: { email, code } }); router.replace(nextPath()) } catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }

  return (
    <main className="body plain" style={{ paddingTop: 56 }}>
      <h1>팀로그</h1>
      <p className="sub">단톡과 회의에서 바뀐 결정을 한곳에 모아요</p>
      {!sent ? (
        <>
          <a className="btn block mt2" href="/api/auth/kakao" onClick={() => sessionStorage.setItem("next", nextPath())} style={{ background: "#fee500", borderColor: "#fee500", color: "#191600", fontWeight: 700 }}>카카오로 시작하기</a>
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
            <label htmlFor="code">{email}로 보낸 6자리 코드</label>
            <input id="code" className="input code6" inputMode="numeric" autoComplete="one-time-code" maxLength={6} required value={code} onChange={e => setCode(e.target.value.replace(/\D/g, ""))} />
            <p className="help">10분 안에 입력해 주세요</p>
          </div>
          {err && <p className="err" role="alert">{err}</p>}
          <button className="btn primary block mt" disabled={busy || code.length !== 6}>확인</button>
          <button type="button" className="btn ghost block mt" onClick={() => { setSent(false); setCode(""); setErr(null) }}>메일 주소 바꾸기</button>
        </form>
      )}
      <p className="help mt2"><a href="/request" style={{ textDecoration: "underline" }}>가입 없이 내 정보 삭제·열람 요청</a></p>
    </main>
  )
}
