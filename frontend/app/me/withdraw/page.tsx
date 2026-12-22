"use client"
import { useEffect, useState } from "react"
import { disablePush } from "@/lib/push"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

type Blocker = { id: number; name: string }

/** P3 탈퇴 확인: 혼자인 정리 담당 팀이 있으면 먼저 넘기거나 팀 삭제를 예약해야 한다(서버도 같은 조건으로 막음) */
export default function Withdraw() {
  const router = useRouter()
  const [blockers, setBlockers] = useState<Blocker[] | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => { api<{ blockers: Blocker[] }>("/auth/withdraw").then(x => setBlockers(x.blockers)).catch(e => setErr(e.message)) }, [])

  async function withdraw() {
    if (busy || !confirm("탈퇴할까요? 되돌릴 수 없어요")) return
    setBusy(true); setErr(null)
    try { await disablePush().catch(() => {}); await api("/auth/withdraw", { method: "POST" }); router.replace("/login?bye=1") } catch (x) { setErr((x as Error).message); setBusy(false) }
  }

  return (
    <main id="main" className="body plain">
      <Link className="back" href="/me"><Icon n="back" />내 계정</Link>
      <h1 className="mt">탈퇴하기 전에<br />확인해 주세요</h1>
      {blockers === null && (err ? <LoadError msg={err} /> : <div className="skel" />)}
      {blockers?.map(b => (
        <div key={b.id} className="warn mt">
          <div className="topic">넘겨야 할 팀이 있어요</div>
          <p style={{ margin: "4px 0 0", overflowWrap: "anywhere" }}>{b.name}의 정리 담당이 나 한 명이에요</p>
          <div className="acts">
            <Link className="btn sm" href={`/teams/${b.id}/team?s=members`}>정리 담당 맡기기</Link>
            <Link className="btn ghost sm" href={`/teams/${b.id}/team?s=data`}>팀 삭제</Link>
          </div>
        </div>
      ))}
      <dl className="list kv mt">
        <div className="row"><dt>올린 대화·내 메시지</dt><dd>팀 기록에 남아요</dd></div>
        <div className="row"><dt>내가 맡은 안 끝난 할 일</dt><dd>담당자 없음으로</dd></div>
        <div className="row"><dt>계정의 메일·로그인 정보</dt><dd>탈퇴하면 지워요</dd></div>
        <div className="row"><dt>대화 속 이름·연결한 슬랙·디스코드 계정</dt><dd>팀에 남아 근거에서 내 말을 가려요</dd></div>
        <div className="row"><dt>나만 남은 팀</dt><dd>7일 뒤에 지워요, 이미 예약된 팀은 그날</dd></div>
      </dl>
      <div className="acts"><Link className="btn sm" href="/me/opt-out">탈퇴 전에 내 메시지 빼기</Link></div>
      {err && blockers !== null && <p className="err" role="alert">{err}</p>}
      <button className="btn danger-fill block mt2" disabled={busy || blockers === null || blockers.length > 0} onClick={withdraw}>{busy ? "탈퇴하는 중" : "탈퇴하기"}</button>
    </main>
  )
}
