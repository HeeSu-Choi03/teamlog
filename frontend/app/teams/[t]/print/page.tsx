"use client"
import { useEffect, useRef, useState } from "react"
import { useParams } from "next/navigation"
import { api, day, isEnded, kstToday, type Decision, type Todo } from "@/lib/api"
import { useTeam } from "@/components/team"
import { LoadError } from "@/components/LoadError"

const LABEL = { CONFIRMED: "확인됨", AI_CONFIDENT: "AI 정리", NEEDS_CHECK: "확인 필요" } as const

/** D6 결정 장부 PDF: 인쇄용 화면을 띄우고 브라우저의 'PDF로 저장'에 맡긴다 */
export default function PrintLedger() {
  const { t } = useParams<{ t: string }>()
  const team = useTeam()
  const [data, setData] = useState<{ ds: Decision[]; todos: Todo[] } | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [tries, setTries] = useState(0)
  useEffect(() => {
    Promise.all([api<Decision[]>(`/teams/${t}/decisions`), api<Todo[]>(`/teams/${t}/board`)])
      .then(([ds, todos]) => { setData({ ds, todos }); setErr(null) }).catch(e => setErr(e.message))
  }, [t, tries])
  const printed = useRef(false) // 팀 정보가 다시 와도(연결 복구 등) 인쇄 창은 한 번만
  useEffect(() => { if (data && team && !printed.current && (data.ds.length || data.todos.length)) { let live = true; const id = setTimeout(() => document.fonts.ready.then(() => { if (live && !printed.current) { printed.current = true; window.print() } }), 300); return () => { live = false; clearTimeout(id) } /* R99: 글꼴이 다 온 뒤 */ } }, [data, team])

  if (err) return <main id="main" className="body"><LoadError what="장부를" retry={() => setTries(n => n + 1)} /></main>
  if (!data || !team) return <main id="main" className="body"><div className="skel" /></main>
  return (
    <main id="main" className="body print">
      {/* R169: 빈 장부면 인쇄 창이 자동으로 뜨지 않으니 안내도 그에 맞게 */}
      {data.ds.length || data.todos.length
        ? <div className="noprint info mt"><span>인쇄 창에서 &lsquo;PDF로 저장&rsquo;을 골라 주세요</span><button className="btn sm" onClick={() => window.print()}>인쇄 창 다시 열기</button></div>
        : <div className="noprint info mt"><span>아직 저장할 결정과 할 일이 없어요</span></div>}
      <h1>{team.name} 결정 장부</h1>
      <p className="sub">{day(kstToday())} 기준, {isEnded(team) ? `${day(team.endsOn)}에 끝난 팀` : `${day(team.endsOn)}까지인 팀`}</p>
      <h2>결정 {data.ds.length}</h2>
      {data.ds.length === 0 ? <p className="sub">아직 결정이 없어요</p> : (
        <table className="tbl"><thead><tr><th>주제</th><th>지금 결정</th><th>상태</th><th>바뀐 과정</th></tr></thead>
          <tbody>{data.ds.map(d => <tr key={d.id}><td>{d.topic}</td><td><b>{d.value}</b></td><td>{LABEL[d.status]}</td><td>{d.history.length > 1 ? d.history.join(" → ") : "없음"}</td></tr>)}</tbody>
        </table>)}
      <h2>할 일 {data.todos.length}</h2>
      {data.todos.length === 0 ? <p className="sub">아직 할 일이 없어요</p> : (
        <table className="tbl"><thead><tr><th>할 일</th><th>담당</th><th>마감</th><th>상태</th></tr></thead>
          <tbody>{data.todos.map(x => <tr key={x.id}><td>{x.task}</td><td>{x.ownerLeft ? "나간 팀원" : x.ownerName ?? "—"}</td><td>{x.due ? day(x.due) : "—"}</td><td>{x.done ? "끝냄" : x.recheck ? "다시 확인" : "진행 중"}</td></tr>)}</tbody>
        </table>)}
    </main>
  )
}
