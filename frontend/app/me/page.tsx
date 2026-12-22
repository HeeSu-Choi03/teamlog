"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { disablePush } from "@/lib/push"
import { LoadError } from "@/components/LoadError"

type Me = { id: number; name: string; email: string | null; kakao: boolean; marketing: boolean }

/** P1 내 계정(모든 팀 공통) */
export default function MyAccount() {
  const router = useRouter()
  const [me, setMe] = useState<Me | null>(null)
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => { api<Me>("/auth/me").then(setMe).catch(e => setErr(e.message)) }, [])

  const go = (href: string, title: string, sub?: string) => (
    <Link className="row go" href={href}><span>{title}{sub && <span className="sub" style={{ display: "block", margin: 0 }}>{sub}</span>}</span><Icon n="chev" /></Link>
  )

  return (
    <main id="main" className="body plain">
      <button className="back" onClick={() => router.replace("/")}><Icon n="back" />닫기</button>
      {!me ? (err ? <LoadError msg={err} /> : <div className="skel" />) : <>
        <div className="mt" style={{ display: "flex", gap: "var(--s3)", alignItems: "center" }}>
          <span className="av" style={{ width: 56, height: 56, fontSize: 20 }} aria-hidden>{Array.from(me.name)[0]}</span>
          <div style={{ minWidth: 0 }}><h1 style={{ margin: 0, overflowWrap: "anywhere" }}>{me.name}</h1><p className="sub" style={{ margin: 0, overflowWrap: "anywhere" }}>{me.kakao ? "카카오 계정으로 로그인" : me.email ? `${me.email} 주소로 로그인` : ""}</p></div>
        </div>
        <div className="list mt2">
          {go("/me/notifications", "알림")}
          <button className="check" role="switch" aria-checked={me.marketing} onClick={() => api("/auth/marketing", { method: "PUT", body: { on: !me.marketing } }).then(() => setMe({ ...me, marketing: !me.marketing })).catch(e => setErr(e.message))}>
            <span>새 기능 소식 받기</span><span className="meta" style={{ marginLeft: "auto", color: "var(--ink-3)" }}>{me.marketing ? "받아요" : "안 받아요"}</span>
          </button>
        </div>
        <h2>개인정보</h2>
        <div className="list">
          {go("/me/opt-out", "내 메시지 빼기", "팀별로 내 메시지와 거기서 나온 인용을 빼요")}
          {go("/request", "내 정보 열람·삭제 요청", "팀로그가 가진 내 정보를 메일로 받아요(10일 안)")}
        </div>
        <div className="list mt2">
          <button className="row go" onClick={() => disablePush().catch(() => {}).then(() => api("/auth/logout", { method: "POST" })).then(() => router.replace("/login"), () => alert("로그아웃하지 못했어요. 연결을 확인하고 다시 해 주세요"))}><span>로그아웃</span><Icon n="out" /></button>
        </div>
        {err && <p className="err" role="alert">{err}</p>}
        <p className="mt2" style={{ textAlign: "center" }}><Link href="/me/withdraw" style={{ color: "var(--bad)", display: "inline-block", padding: "12px 16px" }}>탈퇴하기</Link></p>
      </>}
    </main>
  )
}
