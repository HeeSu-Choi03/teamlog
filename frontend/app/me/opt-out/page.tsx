"use client"
import { Suspense, useEffect, useState } from "react"
import Link from "next/link"
import { useRouter, useSearchParams } from "next/navigation"
import { api } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

type ChatTeam = { id: number; name: string; chatName: string; left: boolean }
type Preview = { team: number; chatName: string; messages: number; quotes: number; soleDecisions?: number; done: boolean }

/** P5 내 메시지 빼기: 나간 팀도 고를 수 있다. 빼면 되돌릴 수 없다 */
export default function Page() { return <Suspense><OptOut /></Suspense> }

function OptOut() {
  const router = useRouter()
  const want = Number(useSearchParams().get("t")) || null
  const [teams, setTeams] = useState<ChatTeam[] | null>(null)
  const [pick, setPick] = useState<number | null>(null)
  const [p, setP] = useState<Preview | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [ok, setOk] = useState(false)

  useEffect(() => {
    // 팀 화면에서 왔는데 그 팀이 목록에 없으면 다른 팀을 대신 고르지 않는다(되돌릴 수 없는 일이라)
    api<ChatTeam[]>("/auth/chat-teams").then(ts => { setTeams(ts); setPick(want ? ts.find(x => x.id === want)?.id ?? null : ts[0]?.id ?? null) }).catch(e => setErr(e.message))
  }, [want])
  const [tries, setTries] = useState(0) // R101: 미리보기만 실패하면 다시 받기
  useEffect(() => {
    if (pick == null) return
    let live = true
    api<Preview>(`/teams/${pick}/opt-out`).then(x => { if (live) setP({ ...x, team: pick }) }).catch(e => { if (live) setErr(e.message) })
    return () => { live = false }
  }, [pick, tries])

  async function run() {
    if (busy || pick == null) return
    if (!confirm("내 메시지를 뺄까요? 뺀 메시지는 되돌릴 수 없어요")) return
    setBusy(true); setErr(null)
    const id = pick
    try { await api(`/teams/${id}/opt-out`, { method: "POST" }); setOk(true); setP({ ...await api<Preview>(`/teams/${id}/opt-out`), team: id }) }
    catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }

  return (
    <main id="main" className="body plain">
      <Link className="back" href="/me"><Icon n="back" />내 계정</Link>
      <h1 className="mt">내 메시지 빼기</h1>
      {teams === null && (err ? <LoadError msg={err} /> : <div className="skel" />)}
      {teams?.length === 0 && <div className="empty"><p>대화 속 이름이 연결된 팀이 없어요</p><p className="sub">정리 담당이 승인할 때 이름을 이어요. 아직 팀에 없으면 가입 없이 요청할 수 있어요</p><Link className="btn mt" href="/request">열람·삭제 요청</Link></div>}
      {teams && teams.length > 0 && <>
        <div className="field"><label htmlFor="team">팀</label>
          <select id="team" className="input" value={pick ?? ""} disabled={busy} onChange={e => { setP(null); setOk(false); setErr(null); setPick(Number(e.target.value)) }}>
            {pick == null && <option value="">팀을 골라 주세요</option>}
            {teams.map(x => <option key={x.id} value={x.id}>{x.name} (대화 속 이름: {x.chatName}){x.left ? ", 나간 팀" : ""}</option>)}
          </select>
        </div>
        {pick == null ? <p className="info mt">이 팀에는 연결된 대화 속 이름이 없어요. 다른 팀을 골라 주세요</p>
          : !p || p.team !== pick ? (!err && <div className="skel" />) : <>
          {ok && <p className="info mt" role="status">뺐어요. 앞으로 올리는 대화에서도 &lsquo;{p.chatName}&rsquo;의 말은 넣지 않아요</p>}
          {!ok && p.done && <p className="info mt">이 팀에서는 이미 뺐어요{p.messages > 0 ? `. 그 뒤 연결된 말 ${p.messages}개가 남아 있어요` : ""}</p>}
          <h2>빠지는 것(되돌릴 수 없어요)</h2>
          <ul className="list" style={{ margin: 0, padding: 0, listStyle: "none" }}>
            <li className="row">내가 보낸 말 원문 {p.messages}개</li>
            <li className="row">그중 결정의 근거로 쓰인 인용 {p.quotes}개</li>
            {!!p.soleDecisions && <li className="row">근거가 내 말뿐인 결정 {p.soleDecisions}개는 근거 없이 장부에 남아요</li>}
          </ul>
          <h2>남는 것</h2>
          <dl className="list kv">
            <div className="row"><dt>결정과 할 일</dt><dd>남고, 근거에서 내 말만 빠져요</dd></div>
            <div className="row"><dt>다음에 올린 대화</dt><dd>같은 이름은 계속 빼요</dd></div>
            <div className="row"><dt>대화 속 이름을 바꾸면</dt><dd>다시 요청해 주세요</dd></div>
            <div className="row"><dt>처리</dt><dd>누르는 즉시 빠져요</dd></div>
          </dl>
        </>}
        {err && teams !== null && <p className="err" role="alert">{err}{!p && pick != null && <> <button className="btn sm" onClick={() => { setErr(null); setTries(n => n + 1) }}>다시 불러오기</button></>}</p>}
        <div className="acts mt2">
          <button className="btn" style={{ flex: 1 }} onClick={() => router.back()}>{ok || (p?.done && p.messages === 0) ? "닫기" : "취소"}</button>
          <button className="btn danger-fill" style={{ flex: 1 }} disabled={busy || !p || p.team !== pick || (p.done && p.messages === 0)} onClick={run}>{busy ? "빼는 중" : "내 메시지 빼기"}</button>
        </div>
      </>}
    </main>
  )
}
