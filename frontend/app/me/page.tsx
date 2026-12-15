"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { disablePush } from "@/lib/push"

type Me = { id: number; name: string; email: string | null; kakao: boolean; marketing: boolean }

/** P1 내 계정 + P3 탈퇴 */
export default function MyAccount() {
  const router = useRouter()
  const [me, setMe] = useState<Me | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [sure, setSure] = useState(false) // 탈퇴는 한 번 더 눌러야
  useEffect(() => { api<Me>("/auth/me").then(setMe).catch(e => setErr(e.message)) }, [])

  async function withdraw() {
    if (busy) return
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
          <Link className="row go" href="/me/notifications"><span>알림</span><Icon n="chev" /></Link>
        </div>
        <div className="list mt">
          <button className="check" role="switch" aria-checked={me.marketing} onClick={() => api("/auth/marketing", { method: "PUT", body: { on: !me.marketing } }).then(() => setMe({ ...me, marketing: !me.marketing })).catch(e => setErr(e.message))}>
            <span>새 기능 소식 받기</span><span className="meta" style={{ marginLeft: "auto", color: "var(--ink-3)" }}>{me.marketing ? "받음" : "안 받음"}</span>
          </button>
        </div>
        <div className="list mt">
          <button className="row go" style={{ width: "100%", background: "none", border: 0, textAlign: "left", font: "inherit" }}
            onClick={() => disablePush().catch(() => {}).then(() => api("/auth/logout", { method: "POST" })).finally(() => router.replace("/login"))}><span>로그아웃</span><Icon n="out" /></button>
        </div>
        {err && <p className="err" role="alert">{err}</p>}
        {!sure ? <button className="btn ghost block mt2" style={{ color: "var(--bad)" }} onClick={() => setSure(true)}>탈퇴하기</button> : (
          <div className="warn mt2" role="alertdialog" aria-labelledby="wd">
            <div className="topic" id="wd">탈퇴할까요?</div>
            <p style={{ marginTop: 4 }}>지워져요: 로그인 정보, 이름, 모든 팀의 멤버 자격</p>
            <p>남아요: 올린 대화(팀 기록). 빼려면 먼저 팀마다 &lsquo;내 메시지 빼기&rsquo;</p>
            <div className="acts"><button className="btn sm" style={{ color: "var(--bad)" }} disabled={busy} onClick={withdraw}>탈퇴</button><button className="btn ghost sm" autoFocus onClick={() => setSure(false)}>취소</button></div>
          </div>
        )}
      </>}
    </main>
  )
}
