"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api, isEnded, type Team } from "@/lib/api"

/** 공유로 받은 메시지: 기록할 수 있는 팀이 하나면 바로 기록 화면, 여럿이면 고른다 */
export default function Share() {
  const router = useRouter()
  const [teams, setTeams] = useState<Team[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [text, setText] = useState("")
  function load() {
    setFailed(false); setTeams(null)
    const q = new URLSearchParams(window.location.search)
    const u = q.get("url") ?? ""
    const raw = q.get("text") ?? ""
    const t = Array.from(raw.includes(u) ? raw : [raw, u].filter(Boolean).join(" ")).slice(0, 2000).join("") // 이모지를 반으로 가르지 않게
    const to = (id: number) => `/teams/${id}/record?text=${encodeURIComponent(t)}`
    setText(t)
    api<Team[]>("/teams").then(ts => {
      const open = ts.filter(x => !isEnded(x) && !x.deletionAt) // 끝난 팀·삭제 예약 팀에는 기록할 수 없다
      if (open.length === 1) router.replace(to(open[0].id))
      else setTeams(open)
    }).catch(() => setFailed(true))
  }
  useEffect(() => { Promise.resolve().then(load) }, []) // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <main id="main" className="body plain">
      <h1 className="mt">어느 팀에 기록할까요</h1>
      {text && <blockquote className="quote clamp">{text}</blockquote>}
      {failed ? (
        <><p className="err" role="alert">팀 목록을 못 불러왔어요</p><button className="btn mt" onClick={load}>다시 불러오기</button></>
      ) : teams === null ? <div className="skel" aria-busy="true" /> : teams.length === 0 ? (
        <><p className="sub">진행 중인 팀이 없어요. 끝난 팀에는 기록할 수 없어요</p><Link className="btn mt" href="/">처음으로</Link></>
      ) : (
        <ul className="list plain mt">
          {teams.map(x => <li key={x.id}><Link className="row go" href={`/teams/${x.id}/record?text=${encodeURIComponent(text)}`}>{x.name}</Link></li>)}
        </ul>
      )}
    </main>
  )
}
