"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useParams, usePathname, useRouter } from "next/navigation"
import { api, ApiError, day, isEnded, ledgerEpoch, saveLedger, useOnline, type Team } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { TeamCtx } from "@/components/team"




/** 위쪽 팀 이름(전환) + 아래 탭 4개(결정, 할 일, 기록, 팀) */
export default function TeamLayout({ children }: { children: React.ReactNode }) {
  const { t } = useParams<{ t: string }>()
  const path = usePathname()
  const router = useRouter()
  const [team, setTeam] = useState<Team | null>(null)
  const online = useOnline()
  const [me, setMe] = useState<{ name: string } | null>(null)
  useEffect(() => { api<{ name: string }>("/auth/me").then(setMe).catch(() => {}) }, [])
  // 탭을 옮길 때마다 새 알림이 있는지 다시 본다
  const [unread, setUnread] = useState(0)
  useEffect(() => { api<{ count: number }>("/notices/unread").then(x => setUnread(x.count)).catch(() => {}) }, [path])

  useEffect(() => {
    const pick = (ts: Team[]) => { const mine = ts.find(x => String(x.id) === t); if (!mine) router.replace("/start"); else setTeam(mine) }
    const since = ledgerEpoch()
    api<Team[]>("/teams").then(ts => { saveLedger("ledger:teams", ts, since); pick(ts) }).catch(e => {
      if (e instanceof ApiError) { router.replace(e.status === 401 ? "/login" : "/start"); return }
      // 서버에 닿지 못하면 이 탭에서 마지막으로 받은 팀 목록으로(로그아웃·401이면 forgetLedger가 지운다)
      try { const c = JSON.parse(sessionStorage.getItem("ledger:teams") ?? "null"); if (c) { pick(c); return } } catch {}
      router.replace("/start")
    })
  }, [t, router, online]) // 다시 이어지면 팀 목록도 새로(끝나는 날 연장 등)

  const base = `/teams/${t}`
  const tabs = [
    { href: base, n: "list", label: "결정", on: path === base || path.startsWith(`${base}/d/`) },
    { href: `${base}/todos`, n: "todo", label: "할 일", on: path.startsWith(`${base}/todos`) },
    { href: `${base}/records`, n: "file", label: "기록", on: path.startsWith(`${base}/records`) },
    { href: `${base}/team`, n: "team", label: "팀", on: path.startsWith(`${base}/team`) },
  ]
  return (
    <TeamCtx.Provider value={team}>
      <header className="apphead">
        <Link href="/start" className="teamsw" aria-label="팀 바꾸기"><b>{team?.name ?? " "}</b><Icon n="down" /></Link>
        <span style={{ display: "flex" }}>
        <Link href="/notices" className="me-link bell" aria-label={unread ? `알림, 새 알림 ${unread}개` : "알림"}><Icon n="bell" />{unread > 0 && <span className="dot" aria-hidden />}</Link>
        <Link href="/me" className="me-link" aria-label="내 계정"><span className="av" aria-hidden>{me?.name.slice(0, 1) ?? ""}</span></Link>
        </span>
      </header>
      <div role="status">{!online && <p className="ended offline">인터넷 연결이 끊겼어요</p>}</div>
      {isEnded(team) && <p className="ended">{day(team!.endsOn)}에 끝난 팀이에요 (읽기 전용)</p>}
      <nav className="tabs" aria-label="메뉴">
        {tabs.map(x => <Link key={x.label} href={x.href} className={`tab${x.on ? " on" : ""}`} aria-current={x.on ? "page" : undefined}><Icon n={x.n} />{x.label}</Link>)}
      </nav>
      {team ? children : <div className="body"><div className="skel" /><div className="skel" /></div>}
    </TeamCtx.Provider>
  )
}
