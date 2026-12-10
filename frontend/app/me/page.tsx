"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api } from "@/lib/api"
import { Icon } from "@/components/Icon"

type Me = { id: number; name: string; email: string | null; kakao: boolean }

/** P1 내 계정 + P3 탈퇴 */
export default function MyAccount() {
  const router = useRouter()
  const [me, setMe] = useState<Me | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => { api<Me>("/auth/me").then(setMe).catch(e => setErr(e.message)) }, [])

  async function withdraw() {
    if (busy || !confirm("탈퇴할까요? 모든 팀에서 나가고 로그인 정보가 지워져요. 올린 대화는 팀 기록으로 남아요. 빼려면 먼저 팀마다 '내 메시지 빼기'를 해 주세요")) return
    setBusy(true); setErr(null)
    try { await api("/auth/withdraw", { method: "POST" }); router.replace("/login") } catch (x) { setErr((x as Error).message); setBusy(false) }
  }

  return (
    <main className="body plain">
      <button className="back" onClick={() => router.back()}><Icon n="back" />닫기</button>
      {!me ? (err ? <p className="err" role="alert">{err}</p> : <div className="skel" />) : <>
        <div className="mt" style={{ display: "flex", gap: "var(--s3)", alignItems: "center" }}>
          <span className="av" style={{ width: 56, height: 56, fontSize: 20 }} aria-hidden>{me.name.slice(0, 1)}</span>
          <div><h1 style={{ margin: 0 }}>{me.name}</h1><p className="sub" style={{ margin: 0 }}>{me.kakao ? "카카오 계정으로 로그인" : `${me.email}로 로그인`}</p></div>
        </div>
        <h2>개인정보</h2>
        <div className="list">
          <Link className="row go" href="/request"><span>내 정보 열람·삭제 요청<span className="sub" style={{ display: "block", margin: 0 }}>팀로그가 가진 내 정보를 메일로 받아요(10일 안)</span></span><Icon n="chev" /></Link>
        </div>
        <div className="list mt">
          <button className="row go" style={{ width: "100%", background: "none", border: 0, textAlign: "left", font: "inherit" }}
            onClick={() => api("/auth/logout", { method: "POST" }).finally(() => router.replace("/login"))}><span>로그아웃</span><Icon n="out" /></button>
        </div>
        {err && <p className="err" role="alert">{err}</p>}
        <button className="btn ghost block mt2" style={{ color: "var(--bad)" }} disabled={busy} onClick={withdraw}>탈퇴하기</button>
      </>}
    </main>
  )
}
