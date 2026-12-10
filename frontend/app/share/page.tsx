"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api, isEnded, type Team } from "@/lib/api"

/** 공유로 받은 메시지: 팀이 하나면 바로 기록 화면, 여럿이면 고른다 */
export default function Share() {
  const router = useRouter()
  const [teams, setTeams] = useState<Team[] | null>(null)
  const [text, setText] = useState("")
  useEffect(() => {
    const q = new URLSearchParams(window.location.search)
    const t = [q.get("text"), q.get("url")].filter(Boolean).join(" ").slice(0, 2000)
    api<Team[]>("/teams").then(ts => {
      const open = ts.filter(x => !isEnded(x))
      if (open.length === 1) router.replace(`/teams/${open[0].id}/record?text=${encodeURIComponent(t)}`)
      else { setText(t); setTeams(open) }
    }).catch(() => setTeams([]))
  }, [router])
  return (
    <main className="body plain">
      <h1 className="mt">어느 팀에 기록할까요</h1>
      {teams === null ? <div className="skel" /> : teams.length === 0 ? <p className="sub">기록할 수 있는 팀이 없어요</p> : (
        <ul className="list plain mt">
          {teams.map(x => <li key={x.id}><Link className="row go" href={`/teams/${x.id}/record?text=${encodeURIComponent(text)}`}>{x.name}</Link></li>)}
        </ul>
      )}
    </main>
  )
}
