"use client"
import { Fragment, useEffect, useState, useCallback, useRef } from "react"
import Link from "next/link"
import { useParams, usePathname, useRouter } from "next/navigation"
import { api, ApiError, day, isEnded, ledgerEpoch, saveLedger, useOnline, type Team } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"
import { TeamCtx, TeamRefresh } from "@/components/team"
import { Sheet } from "@/components/Sheet"
import { dropForeignPush } from "@/lib/push"

/** B11 팀 전환: 지금 팀을 맨 위 표시, 끝난 팀은 접어 둔다 */
function TeamSheet({ current, onClose }: { current: string; onClose: () => void }) {
  const [ts, setTs] = useState<Team[] | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [old, setOld] = useState(false)
  const [tries, setTries] = useState(0)
  useEffect(() => { api<Team[]>("/teams").then(x => { setTs(x); setErr(null) }).catch(e => setErr(e.message)) }, [tries])
  // 지금 팀은 끝났어도 맨 위에 보인다
  const here = (x: Team) => String(x.id) === current
  const live = (ts ?? []).filter(x => !isEnded(x) || here(x)).sort((a, b) => Number(here(b)) - Number(here(a))), ended = (ts ?? []).filter(x => isEnded(x) && !here(x))
  const row = (x: Team) => {
    const on = String(x.id) === current
    return (
      <Link key={x.id} href={`/teams/${x.id}`} className={`row go pick${on ? " on" : ""}`} aria-current={on ? "page" : undefined} onClick={onClose}>
        <span className={`radio${on ? " on" : ""}`} aria-hidden />
        <span style={{ minWidth: 0 }}><b style={{ overflowWrap: "anywhere" }}>{x.name}</b>
          <span className="sub" style={{ display: "block", margin: 0 }}>{x.role === "ORGANIZER" ? "정리 담당" : "팀원"}, {isEnded(x) ? `${day(x.endsOn)} 끝남` : `${day(x.endsOn)}까지`}</span></span>
      </Link>
    )
  }
  return (
    <Sheet label="team-sheet-title" onClose={onClose} fallback={() => document.querySelector<HTMLElement>(".teamsw")}>
      <h2 id="team-sheet-title" style={{ marginTop: 0 }}>내 팀</h2>
      {err && <LoadError msg={err} retry={() => setTries(n => n + 1)} />}
      {ts === null && !err && <div className="skel" />}
      {live.length > 0 && <div className="list">{live.map(row)}</div>}
      <div className="list mt">
        <Link href="/start?new=1" className="row go" onClick={onClose}><span>새 팀 만들기</span><Icon n="chev" /></Link>
        <Link href="/start?link=1" className="row go" onClick={onClose}><span>받은 초대 링크로 들어가기</span><Icon n="chev" /></Link>
        {ended.length > 0 && <button className="row go" aria-expanded={old} onClick={() => setOld(!old)}><span>끝난 팀 {ended.length}개 {old ? "접기" : "보기"}</span><Icon n="down" /></button>}
      </div>
      {old && <div className="list mt">{ended.map(row)}</div>}
    </Sheet>
  )
}

/** 위쪽 팀 이름(전환) + 아래 탭 4개(결정, 할 일, 기록, 팀) */
export default function TeamLayout({ children }: { children: React.ReactNode }) {
  const { t } = useParams<{ t: string }>()
  const path = usePathname()
  const router = useRouter()
  const [team, setTeam] = useState<Team | null>(null)
  const online = useOnline()
  const [sw, setSw] = useState(false)
  const [me, setMe] = useState<{ name: string } | null>(null)
  useEffect(() => { api<{ name: string }>("/auth/me").then(setMe).catch(() => {}); dropForeignPush().catch(() => {}) }, [])
  // 탭을 옮길 때마다 새 알림이 있는지 다시 본다
  const [unread, setUnread] = useState(0)
  useEffect(() => { api<{ count: number }>("/notices/unread").then(x => setUnread(x.count)).catch(() => {}) }, [path])

  const [failT, setFailT] = useState<string | null>(null) // 실패한 팀(다른 팀으로 가면 저절로 풀림)
  const failed = failT === t
  // 다시 받기는 조용히: 실패해도 지금 팀 정보를 그대로 둔다(옛 저장본이나 실패 화면으로 바꾸지 않게)
  const refreshNo = useRef(0) // CR#96: 겹친 다시 받기 중 늦게 온 옛 응답이 새 초대 링크를 옛 것으로 되돌리지 않게
  const refreshTeam = useCallback(() => {
    const since = ledgerEpoch(); const n = ++refreshNo.current
    api<Team[]>("/teams").then(ts => { if (n !== refreshNo.current) return; saveLedger("ledger:teams", ts, since); const mine = ts.find(x => String(x.id) === t); if (mine) setTeam(cur => cur && cur.id !== mine.id ? cur : mine) }).catch(() => {}) // R118: 그사이 팀을 바꿨으면 옛 응답을 쓰지 않는다
  }, [t])
  const [tries, setTries] = useState(0)
  useEffect(() => {
    let live = true // R118: 늦게 온 옛 팀의 응답이 새 팀을 덮지 않게
    const pick = (ts: Team[]) => { if (!live) return; const mine = ts.find(x => String(x.id) === t); if (!mine) router.replace("/start?gone=1"); else setTeam(mine) }
    const since = ledgerEpoch()
    api<Team[]>("/teams").then(ts => { saveLedger("ledger:teams", ts, since); pick(ts) }).catch(e => {
      // 로그인 끊김은 로그인으로, 팀이 없거나 권한이 없으면 시작으로. 서버 오류는 여기서 다시 시도하게(시작 화면도 같은 목록이라 또 실패한다)
      if (e instanceof ApiError && (e.status === 401 || e.status === 403 || e.status === 404)) { router.replace(e.status === 401 ? "/login" : "/start?gone=1"); return }
      // 서버에 닿지 못하면 이 탭에서 마지막으로 받은 팀 목록으로(로그아웃·401이면 forgetLedger가 지운다)
      try { const c = JSON.parse(sessionStorage.getItem("ledger:teams") ?? "null"); if (c) { pick(c); return } } catch {}
      if (live) setFailT(t)
    })
    return () => { live = false }
  }, [t, router, online, tries]) // 다시 이어지면 팀 목록도 새로(끝나는 날 연장 등)

  const base = `/teams/${t}`
  const tabs = [
    { href: base, n: "list", label: "결정", on: path === base || path.startsWith(`${base}/d/`) },
    { href: `${base}/todos`, n: "todo", label: "할 일", on: path.startsWith(`${base}/todos`) },
    { href: `${base}/records`, n: "file", label: "기록", on: path.startsWith(`${base}/records`) },
    { href: `${base}/team`, n: "team", label: "팀", on: path.startsWith(`${base}/team`) },
  ]
  return (
    <TeamCtx.Provider value={team}><TeamRefresh.Provider value={refreshTeam}>
      <header className="apphead">
        <button className="teamsw" title={team?.name} aria-label={`${team?.name ?? ""}, 팀 바꾸기`} aria-haspopup="dialog" onClick={() => setSw(true)}><b>{team?.name ?? " "}</b><Icon n="down" /></button>
        <span style={{ display: "flex" }}>
        <Link href="/notices" className="me-link bell" aria-label={unread ? `알림, 새 알림 ${unread}개` : "알림"}><Icon n="bell" />{unread > 0 && <span className="dot" aria-hidden />}</Link>
        <Link href="/me" className="me-link" aria-label="내 계정"><span className="av" aria-hidden>{me ? Array.from(me.name)[0] : ""}</span></Link>
        </span>
      </header>
      <div role="status">{!online && <p className="ended offline">인터넷 연결이 끊겼어요</p>}</div>
      {isEnded(team) && <p className="ended">{day(team!.endsOn)}에 끝난 팀이에요 (읽기 전용)</p>}
      {!isEnded(team) && team?.deletionAt && <p className="ended">삭제가 예약된 팀이라 읽기만 할 수 있어요{team.role === "ORGANIZER" ? ". 팀 탭에서 예약을 취소할 수 있어요" : ""}</p>}
      <nav className="tabs" aria-label="메뉴">
        {tabs.map(x => <Link key={x.label} href={x.href} className={`tab${x.on ? " on" : ""}`} aria-current={x.on ? "page" : undefined}><Icon n={x.n} />{x.label}</Link>)}
      </nav>
      {sw && <TeamSheet current={t} onClose={() => setSw(false)} />}
      {team && String(team.id) === t ? <Fragment key={t}>{children}</Fragment> : failed ? <main id="main" className="body"><LoadError what="팀을" retry={() => { setFailT(null); setTries(n => n + 1) }} /></main> : <main id="main" className="body" aria-busy="true"><div className="skel" /><div className="skel" /></main>}
    </TeamRefresh.Provider></TeamCtx.Provider>
  )
}
