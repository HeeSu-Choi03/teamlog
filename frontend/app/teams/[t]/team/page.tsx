"use client"
import Link from "next/link"
import { useCallback, useEffect, useRef, useState, useContext } from "react"
import { useParams, useRouter, useSearchParams } from "next/navigation"
import { addDays, api, ApiError, day, downloadLedger, forgetLedger, UPLOAD_CONSENT, isEnded, jo, isLocked, kstToday, useMedia, type Member } from "@/lib/api"
import { useTeam, TeamRefresh } from "@/components/team"
import { Icon } from "@/components/Icon"
import { disablePush } from "@/lib/push"
import { useToast } from "@/components/useToast"
import { Sheet } from "@/components/Sheet"
import { LoadError } from "@/components/LoadError"

type Channel = { kind: string; channel: string }
const TITLE: Record<string, string> = { info: "팀 정보", members: "팀원", reports: "들어온 신고", invite: "초대 링크", import: "대화 가져오기", data: "팀 데이터", me: "내 참여" }

/** D1 팀 탭 + D2 멤버·승인 + D3 내보내기 확인 + D4 초대 링크 + D11 대화 가져오기 연결 + D6 팀 데이터 + D7 삭제 예약 + P5 내 메시지 빼기 */
export default function TeamTab() {
  const { t } = useParams<{ t: string }>()
  const router = useRouter()
  const team = useTeam()
  const { toast, view } = useToast()
  const org = team?.role === "ORGANIZER"
  const refreshTeam = useContext(TeamRefresh)
  const dflt = (p: Member) => (!org && p.chatName) || p.writtenName
  const live = org && !isEnded(team) // 끝난 팀은 읽기 전용: 바꾸는 버튼을 숨긴다(나가기·내 메시지 빼기, 그리고 CR#96: 권한 회수·연결 끊기·계정 연결은 남김)
  const open = live && !team?.deletionAt // R95: 삭제가 예약되면 서버가 막는 것(승인 방식·초대 링크·연결·채널 추가·이름)만 숨긴다. 끊기·역할·내보내기는 남김
  const approver = org || !!team?.anyoneApproves // D4: 팀이 '누구나'로 두면 팀원도 승인
  const raw = useSearchParams().get("s") // D1: 없으면 메뉴, 있으면 그 하위 화면
  const wide = useMedia("(min-width:1024px)") // W7: 넓은 화면은 왼쪽 메뉴 + 오른쪽 하위 화면(기본 멤버)
  const sec = (raw && raw in TITLE && (org || !["invite", "reports", "info"].includes(raw)) ? raw : null) ?? (wide ? "members" : null)
  const head = useRef<HTMLHeadingElement>(null)
  useEffect(() => { if (raw && sec && !wide) head.current?.focus() }, [raw, sec, wide]) // 넓은 화면은 메뉴에 포커스를 둔다 // 하위 화면으로 가면 제목에서 읽기 시작
  const [members, setMembers] = useState<Member[]>([])
  const [got, setGot] = useState(false) // R88: 불러오기 전엔 0명으로 보이지 않게
  const [pending, setPending] = useState<Member[]>([])
  const [names, setNames] = useState<Record<number, string>>({})
  const [chat, setChat] = useState<{ name: string; lastAt: string; linked: boolean }[]>([])
  const [chatErr, setChatErr] = useState(false) // A10 올린 대화의 이름
  const [channels, setChannels] = useState<Channel[]>([])
  const [slack, setSlack] = useState<string | null | undefined>(undefined) // R98: undefined 불러오는 중, "?" 실패(연결 버튼을 잘못 띄우지 않게)
  const [discord, setDiscord] = useState<boolean | null>(null)
  const [kakaoUntil, setKakaoUntil] = useState<string | null>(null) // null 불러오는 중, "" 없음, "?" 실패
  const [accounts, setAccounts] = useState<{ account: string; name: string }[]>([])
  const [linked, setLinked] = useState<{ account: string; name: string; member: string }[]>([]) // R177: 연결된 계정(정리 담당이 풀거나 대신 연결)
  // R124: 팀원은 내 대화 속 이름과 같은 이름의 계정만 스스로 이을 수 있다(서버 linkAccount). 다른 이름은 정리 담당이 잇는다
  const nm = (s: string | null | undefined) => (s ?? "").replace(/\s/g, "").toLowerCase()
  const myChat = nm(members.find(m => m.id === team?.memberId)?.chatName)
  const mineAcc = org ? accounts : accounts.filter(a => myChat !== "" && nm(a.name) === myChat)
  const [deletionAt, setDeletionAt] = useState<string | null>(null)
  const [reports, setReports] = useState<{ id: number; decisionId: number; topic: string; kind: string; note: string }[]>([])
  const [kind, setKind] = useState("SLACK"); const [ch, setCh] = useState("")
  const [err, setErr] = useState<string | null>(null)

  const [failed, setFailed] = useState(false) // 하나라도 못 불러오면 0명·없음으로 보이지 않게 알린다
  const load = useCallback(() => {
    // R91: 다 받은 뒤 한 번에 정한다(다시 받기에 성공하면 앞의 실패 표시가 풀리게)
    let bad = false; const fail = () => { bad = true }; const ps: Promise<unknown>[] = []
    ps.push(api<Member[]>(`/teams/${t}/members`).then(m => { setMembers(m); setGot(true) }).catch(fail))
    api<Channel[]>(`/teams/${t}/channels`).then(setChannels).catch(() => {})
    api<{ workspace: string | null }>(`/teams/${t}/slack`).then(r => setSlack(r.workspace)).catch(() => setSlack("?"))
    api<{ connected: boolean }>(`/teams/${t}/discord`).then(r => setDiscord(r.connected)).catch(() => {})
    // D11: 카톡은 마지막으로 올린 대화가 어디까지인지
    api<{ until: string | null }>(`/teams/${t}/sources/kakao`).then(x => setKakaoUntil(x.until ?? "")).catch(() => setKakaoUntil("?"))
    api<{ account: string; name: string }[]>(`/teams/${t}/accounts/unlinked`).then(setAccounts).catch(() => {})
    if (org) api<{ account: string; name: string; member: string }[]>(`/teams/${t}/accounts/linked`).then(setLinked).catch(() => {})
    ps.push(api<{ at: string | null }>(`/teams/${t}/deletion`).then(r => setDeletionAt(r.at)).catch(fail))
    // 정리 담당이 '정리 담당만'으로 되돌린 뒤의 403은 조용히(팀 정보만 다시 받는다)
    if (approver) api<typeof chat>(`/teams/${t}/chat-names`).then(c => { setChat(c); setChatErr(false) }).catch(() => setChatErr(true)) // R110: 못 받은 것을 "대화 없음"으로 보이지 않게
    if (approver) ps.push(api<Member[]>(`/teams/${t}/pending`).then(setPending).catch(x => { if (x instanceof ApiError && x.status === 403) { setPending([]); refreshTeam() } else fail() }))
    if (org) ps.push(api<typeof reports>(`/teams/${t}/reports`).then(setReports).catch(fail))
    Promise.all(ps).then(() => setFailed(bad))
  }, [t, org, approver, refreshTeam])
  useEffect(() => { load() }, [load])

  const [busy, setBusy] = useState(false)
  async function act(fn: () => Promise<unknown>, done?: string): Promise<boolean> {
    if (busy) return false
    setBusy(true); setErr(null)
    try { await fn(); if (done) toast(done); load(); setTimeout(() => { if (document.activeElement === document.body) head.current?.focus() }, 400); return true } // R114: 승인한 줄이 사라져도 포커스를 제목으로
    catch (x) { setErr((x as Error).message); toast((x as Error).message); if (x instanceof ApiError && (x.status === 409 || x.status === 403)) load() /* R183: 그사이 처리된 줄이 남지 않게 */; return false } finally { setBusy(false) } // 위 알림은 화면 위에 있어 내려와 있을 때도 보이게 토스트를 같이 둔다
  }
  useEffect(() => {
    const q = new URLSearchParams(window.location.search)
    if (q.get("slack") === "ok" || q.get("discord") === "ok") toast("연결했어요")
  }, [toast])
  // 링크를 새로 만들면 팀 정보를 다시 받기 전까지 새 토큰을 쓴다
  // R177: 만든 때의 서버 값(base)과 같을 때만 쓴다. 다른 정리 담당이 또 바꿔 팀 정보가 달라지면 서버 값을 따른다
  const [invite, setInvite] = useState<{ token: string; base?: string } | null>(null)
  const token = invite && invite.base === team?.invite ? invite.token : team?.invite
  const link = typeof window !== "undefined" && token ? `${window.location.origin}/join/${token}` : ""
  const copyLink = () => Promise.resolve().then(() => navigator.clipboard.writeText(link)).then(() => toast(team?.anyoneApproves ? "초대 링크를 복사했어요. 요청이 오면 팀 탭에서 승인할 수 있어요" : "초대 링크를 복사했어요. 들어오면 정리 담당이 승인해요"), () => toast("복사하지 못했어요. 정리 담당에게 링크를 받아 주세요")) // R106: 넓은 화면 메뉴에서도 쓴다
  // D3·D7 확인 창
  const [out, setOut] = useState<Member | null>(null)
  const [del, setDel] = useState(false); const [typed, setTyped] = useState("")
  const y = (iso: string) => `${iso.slice(0, 4)}년 ${day(iso)}`
  // 한글 조합 방식(NFC/NFD)·공백 차이로 같은 이름이 안 맞는 일이 없게
  const norm = (x: string) => x.normalize("NFC").trim().replace(/\s+/g, " ").toLowerCase()
  const nameOk = !!team && norm(typed) === norm(team.name)
  const others = members.length - 1 // 나를 뺀 승인된 팀원(정리 담당 포함)
  async function exportLedger() { await act(() => downloadLedger(t, team?.name)) }

  return (
    <main id="main" className={"body" + (wide ? " setgrid" : "")}>
      {wide && <nav className="subnav" aria-label="팀 설정">
        {Object.entries(TITLE).filter(([k]) => (org || !["invite", "reports", "info"].includes(k)) && (k !== "reports" || reports.length > 0 || sec === "reports"))
          .map(([k, v]) => <Link key={k} href={`?s=${k}`} aria-current={sec === k ? "page" : undefined}>{v}
            {k === "members" && approver && pending.length > 0 && <span className="meta">승인 대기 {pending.length}</span>}
            {k === "reports" && !failed && <span className="meta">{reports.length}건</span>}</Link>)}
        {!org && link && !isLocked(team) && <button type="button" onClick={copyLink}>초대 링크 복사</button>}
        {team && <p className="sub">{team.name}, {day(team.endsOn)}까지. 나는 {org ? "정리 담당" : "팀원"}</p>}
      </nav>}
      <div className="setmain">
      {sec ? <>
        <Link className="back" href={`/teams/${t}/team`}><Icon n="back" />팀 설정</Link>
        <h1 ref={head} tabIndex={-1} style={{ marginBottom: "var(--s4)", outline: "none" }}>{TITLE[sec] ?? "팀 설정"}{sec === "members" && got && ` ${members.length}`}</h1>
      </> : <>
        <h1 className="mt">팀 설정</h1>
        <p className="sub">{team?.name}, {team && day(team.endsOn)}까지. 나는 {org ? "정리 담당" : "팀원"}</p>
      </>}
      {failed && <LoadError what="팀 정보를" retry={() => { setFailed(false); load() }} />}
      {err && <p className="err" role="alert">{err}</p>}

      {deletionAt && <div className="warn mt"><div className="topic">삭제를 예약했어요</div><p style={{ marginTop: 4 }}>{day(new Date(Date.parse(deletionAt) + 9 * 3600e3).toISOString())}에 팀의 모든 기록을 지워요</p>
        {org && <div className="acts"><button className="btn sm" onClick={() => act(async () => { await api(`/teams/${t}/deletion`, { method: "DELETE" }); refreshTeam() }, "삭제 예약을 취소했어요")}>예약 취소</button></div>}</div>}

      {!sec && <>
        <div className="list mt">
          {org && <Link className="row go" href="?s=info"><span style={{ minWidth: 0 }}>팀 정보<span className="sub" style={{ display: "block", margin: 0, overflowWrap: "anywhere" }}>{team?.name}, {team && day(team.endsOn)}까지</span></span><Icon n="chev" /></Link>}
          <Link className="row go" href="?s=members"><span>팀원</span><span className="meta">{[failed || !got ? "" : `${members.length}명`, !failed && approver && pending.length > 0 ? `승인 대기 ${pending.length}` : ""].filter(Boolean).join(", ")}</span><Icon n="chev" /></Link>
          {org && reports.length > 0 && <Link className="row go" href="?s=reports"><span>들어온 신고</span><span className="meta">{reports.length}건</span><Icon n="chev" /></Link>}
          {org && <Link className="row go" href="?s=invite"><span>초대 링크</span><Icon n="chev" /></Link>}
          {!org && link && !isLocked(team) && <button className="row go" onClick={copyLink}><span>초대 링크 복사</span><Icon n="chev" /></button>}
          <Link className="row go" href="?s=import"><span>대화 가져오기</span><span className="meta">{[...new Set(channels.map(c => c.kind === "SLACK" ? "슬랙" : "디스코드"))].join(", ") || "연결 없음"}</span><Icon n="chev" /></Link>
        </div>
        <div className="list mt">
          <Link className="row go" href="?s=data"><span>팀 데이터<span className="sub" style={{ display: "block", margin: 0 }}>내보내기, 지우는 때{org && ", 끝내기, 삭제"}</span></span><Icon n="chev" /></Link>
          <Link className="row go" href="?s=me"><span>내 참여<span className="sub" style={{ display: "block", margin: 0 }}>내 메시지 빼기, 팀 나가기, 로그아웃</span></span><Icon n="chev" /></Link>
        </div>
        {!org && members.some(m => m.role === "ORGANIZER") && <p className="sub mt">변경은 정리 담당({members.filter(m => m.role === "ORGANIZER").map(m => m.chatName ?? m.writtenName).join(", ")})에게 요청해요</p>}
      </>}

      {sec === "members" && approver && pending.length > 0 && <>
        <h2>승인을 기다리는 사람 {pending.length}</h2>
        <div className="list">
          {pending.map(p => { // R124: 팀원은 전에 이어졌던 이름으로 다시 들어오는 사람만 승인할 수 있다(서버 approve)
            const pick = (names[p.id] ?? dflt(p)).trim(), hit = chat.find(c => c.name === pick)
            const same = pending.filter(o => o.id !== p.id && (names[o.id] ?? dflt(o)).trim() === pick).length
            return (
            <div key={p.id} className="row">
              <div style={{ fontWeight: 700 }}>{p.writtenName}님이 들어오려 해요</div>
              {p.requestedAt && <div className="sub" style={{ margin: 0 }}>{day(p.requestedAt)} {p.requestedAt.slice(11, 16)} 요청</div>}
              <div className="field" style={{ marginTop: 8 }}><label htmlFor={`c${p.id}`}>연결할 대화 속 이름</label>
                <input id={`c${p.id}`} className="input" maxLength={50} list={`cl${p.id}`} value={names[p.id] ?? dflt(p)} onChange={e => setNames({ ...names, [p.id]: e.target.value })} aria-describedby={`ch${p.id}`} />
                <datalist id={`cl${p.id}`}>{chat.filter(c => !c.linked).map(c => <option key={c.name} value={c.name} />)}</datalist>
                <p className="help" id={`ch${p.id}`}>{chatErr ? "대화 속 이름을 불러오지 못했어요. 직접 적어 주세요" : chat.length === 0 ? "아직 올린 대화가 없어요" : hit ? `이 이름의 마지막 메시지 ${day(hit.lastAt)} ${hit.lastAt.slice(11, 16)}${hit.linked ? ", 이미 팀원에 이어진 이름이에요" : ""}` : "올린 대화에 없는 이름이에요"}{same > 0 ? `. 같은 이름의 다른 요청 ${same}개` : ""}</p></div>
              {isLocked(team) && <p className="help">{isEnded(team) ? "끝난 팀이라" : "삭제가 예약된 팀이라"} 승인할 수 없어요</p>} {/* R183 */}
              {!org && !p.chatName && <p className="help">처음 들어오는 사람은 정리 담당이 승인해요</p>}
              <div className="acts">
                <button className="btn primary sm" disabled={busy || !approver || isLocked(team) || (!org && !p.chatName)} onClick={() => act(() => api(`/teams/${t}/members/${p.id}/approve`, { body: { chatName: names[p.id] ?? dflt(p) } }), "승인했어요")}>승인</button>
                <button className="btn sm" disabled={busy || !approver || isLocked(team)} onClick={() => act(() => api(`/teams/${t}/members/${p.id}/reject`, { method: "POST" }), "거절했어요")}>거절</button>
              </div>
            </div>
          )})}
          {!org && <div className="row sub" style={{ margin: 0 }}>처음 들어오는 사람은 정리 담당이 승인해요. 팀원은 전에 팀에 있던 사람만 다시 승인할 수 있어요</div>}
          {chat.length > 0 && <div className="row sub" style={{ margin: 0 }}>{chat.length >= 200 ? "대화에 나온 사람이 많아 200명만 셌어요. " : ""}대화에 나온 사람 {chat.length}명 중 {chat.filter(c => c.linked).length}명이 들어왔어요{chat.some(c => !c.linked) ? `. 아직 안 들어온 사람: ${chat.filter(c => !c.linked).slice(0, 5).map(c => c.name).join(", ")}${chat.filter(c => !c.linked).length > 5 ? " 등" : ""}` : ""}</div>}
        </div>
      </>}

      {sec === "reports" && org && reports.length > 0 && <>
        <div className="list">
          {reports.map(r => (
            <div key={r.id} className="row">
              <div className="topic"><span>{r.topic}</span><span className="tag">{r.kind === "PRIVACY" ? "개인정보" : "잘못 정리"}</span></div>
              {r.note && <p style={{ marginTop: 4, overflowWrap: "anywhere" }}>{r.note}</p>}
              <div className="acts">
                <Link className="btn sm" href={`/teams/${t}/d/${r.decisionId}`}>결정 보기</Link>
                <button className="btn sm" disabled={busy} onClick={() => act(() => api(`/teams/${t}/reports/${r.id}/resolve`, { method: "POST" }), "처리했어요")}>처리 완료</button>
              </div>
            </div>
          ))}
        </div>
      </>}

      {sec === "reports" && org && reports.length === 0 && <p className="sub">처리할 신고가 없어요</p>}
      {sec === "members" && <>
      {approver && pending.length > 0 && <h2>팀원</h2>}
      {wide ? (
        <div className="list"><table className="tbl" aria-label="팀원">
          <thead><tr><th>대화 속 이름</th><th>적은 이름</th><th>역할</th><th>들어온 날</th>{org && <th><span className="sr-only">바꾸기</span></th>}</tr></thead>
          <tbody>{members.map(m => (
            <tr key={m.id}>
              <td><b>{m.chatName ?? m.writtenName}</b>{m.id === team?.memberId && " (나)"}</td><td>{m.writtenName}</td>
              <td>{m.role === "ORGANIZER" ? "정리 담당" : "팀원"}</td><td>{m.joinedOn ? day(m.joinedOn) : "—"}</td>
              {org && <td style={{ textAlign: "right", whiteSpace: "nowrap" }}>{org && m.id !== team?.memberId && <> {/* R177: 삭제 예약 중에도 역할·내보내기는 된다(서버와 같게) */}
                <button className="btn sm" disabled={busy} aria-label={`${m.chatName ?? m.writtenName} ${m.role === "ORGANIZER" ? "담당 풀기" : "담당 맡기기"}`} onClick={() => (m.role === "ORGANIZER" ? confirm(`${m.chatName ?? m.writtenName}님의 정리 담당을 풀까요?`) /* R183 */ : confirm(`${m.chatName ?? m.writtenName}님에게 정리 담당을 맡길까요?\n\n팀원 내보내기, 초대 링크 바꾸기, 팀 삭제도 할 수 있게 돼요`)) && act(() => api(`/teams/${t}/members/${m.id}/role`, { method: "PUT", body: { organizer: m.role !== "ORGANIZER" } }), m.role === "ORGANIZER" ? "담당을 풀었어요" : "정리 담당을 맡겼어요")}>{m.role === "ORGANIZER" ? "담당 풀기" : "담당 맡기기"}</button>{" "}
                <button className="btn sm danger" aria-label={`${m.chatName ?? m.writtenName} 팀에서 내보내기`} onClick={() => setOut(m)}>팀에서 내보내기</button></>}</td>}
            </tr>
          ))}</tbody>
        </table></div>
      ) :
      <div className="list">
        {members.map(m => (
          <div key={m.id} className="stat" style={{ flexWrap: "wrap" }}>
            <span style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0, flex: "1 0 auto", maxWidth: "100%" }}><span className="av" aria-hidden="true">{[...new Intl.Segmenter("ko", { granularity: "grapheme" }).segment(m.chatName ?? m.writtenName)][0]?.segment}</span>
              <span style={{ minWidth: 0, overflowWrap: "anywhere" }}>{m.chatName ?? m.writtenName}</span>{m.role === "ORGANIZER" && <span className="tag">정리 담당</span>}</span>
            {org && m.id !== team?.memberId && (
              <span style={{ display: "flex", gap: 4, marginLeft: "auto" }}>
                <button className="btn sm" disabled={busy} aria-label={`${m.chatName ?? m.writtenName} ${m.role === "ORGANIZER" ? "담당 풀기" : "담당 맡기기"}`} onClick={() => (m.role === "ORGANIZER" ? confirm(`${m.chatName ?? m.writtenName}님의 정리 담당을 풀까요?`) /* R183 */ : confirm(`${m.chatName ?? m.writtenName}님에게 정리 담당을 맡길까요?\n\n팀원 내보내기, 초대 링크 바꾸기, 팀 삭제도 할 수 있게 돼요`)) && act(() => api(`/teams/${t}/members/${m.id}/role`, { method: "PUT", body: { organizer: m.role !== "ORGANIZER" } }), m.role === "ORGANIZER" ? "담당을 풀었어요" : "정리 담당을 맡겼어요")}>{m.role === "ORGANIZER" ? "담당 풀기" : "담당 맡기기"}</button>
                <button className="btn sm danger" aria-label={`${m.chatName ?? m.writtenName} 팀에서 내보내기`} onClick={() => setOut(m)}>팀에서 내보내기</button>
              </span>
            )}
          </div>
        ))}
      </div>}

      </>}

      {sec === "info" && org && team && <TeamInfo key={team.id} />}
      {sec === "invite" && org && <>
        {isLocked(team) && <p className="help">{isEnded(team) ? "끝난 팀이라" : "삭제가 예약된 팀이라"} 초대 링크로 새로 들어올 수 없어요</p>} {/* R183 */}
        {!isLocked(team) && <div className="quote" style={{ display: "flex", alignItems: "center", gap: 8 }}><span style={{ flex: 1, overflowWrap: "anywhere", fontSize: 15 }}>{link}</span>
          <button className="btn sm" onClick={() => Promise.resolve().then(() => navigator.clipboard.writeText(link)).then(() => toast("초대 링크를 복사했어요"), () => toast("복사하지 못했어요. 초대 링크를 길게 눌러 복사해 주세요"))}><Icon n="copy" />복사</button></div>}
        {open && <Link className="row go list mt" href={`/teams/${t}/notice`}><span>단톡방에 알릴 메시지</span><Icon n="chev" /></Link>}
        <fieldset className="field mt2"><legend>누가 승인할 수 있나요</legend>
          <div className="list">
            {([[false, "정리 담당만", members.filter(m => m.role === "ORGANIZER").map(m => m.chatName ?? m.writtenName).join(", ")], [true, "들어온 팀원 누구나", null]] as const).map(([v, l, sub]) =>
              <label key={l} className="row" style={{ display: "flex", gap: 12, alignItems: "center", cursor: "pointer" }}>
                <input type="radio" name="appr" value={String(v)} checked={!!team?.anyoneApproves === v} disabled={busy || !open} style={{ width: 20, height: 20, accentColor: "var(--accent)" }}
                  onChange={() => act(async () => { await api(`/teams/${t}/approvers`, { method: "PUT", body: { anyone: v } }); refreshTeam() }, "승인할 수 있는 사람을 바꿨어요")} />
                <span>{l}{sub && <span className="sub" style={{ display: "block", margin: 0 }}>{sub}</span>}</span></label>)}
          </div></fieldset>
        <button className="btn block mt" disabled={busy || !open} onClick={() => confirm("초대 링크를 새로 만들까요? 지금 초대 링크로는 더 들어올 수 없어요") &&
          act(async () => { const r = await api<{ invite: string }>(`/teams/${t}/invite/reset`, { method: "POST" }); setInvite({ token: r.invite, base: team?.invite ?? undefined }); refreshTeam() }, "새 초대 링크를 만들었어요. 단톡 공지도 바꿔 주세요")}>새 링크 만들기</button>
      </>}

      {sec === "import" && <>
      <p className="sub" style={{ marginTop: 0 }}>카톡·슬랙·디스코드에서 가져온 결정이 한 장부에 같이 쌓여요</p>
      <div className="list">
        <div className="stat"><span style={{ minWidth: 0, overflowWrap: "anywhere" }}>카카오톡<span className="sub" style={{ display: "block", margin: 0 }}>{kakaoUntil === null ? "불러오는 중" : kakaoUntil === "?" ? "불러오지 못했어요" : kakaoUntil ? `${day(kakaoUntil)} ${kakaoUntil.slice(11, 16)}까지 올렸어요` : "아직 올리지 않았어요"}</span></span>
          {!isLocked(team) && <Link className="btn sm" href={`/teams/${t}/records`}>올리기</Link>}</div>
        <div className="stat"><span style={{ minWidth: 0, overflowWrap: "anywhere" }}>슬랙<span className="sub" style={{ display: "block", margin: 0 }}>{slack === undefined ? "불러오는 중" : slack === "?" ? "연결 상태를 불러오지 못했어요" : slack ? `${slack} 워크스페이스` : (org ? "채널에 봇을 넣으면 새 메시지를 가져와요" : "정리 담당이 연결해요")}</span></span>
          <span style={{ display: "flex", gap: 4, alignItems: "center", flex: "none" }}>
            {slack && slack !== "?" && <span className="tag ok"><Icon n="check" />연결됨</span>}
            {org && slack !== undefined && slack !== "?" && (slack ? <button className="btn ghost sm" onClick={() => confirm("슬랙 연결을 끊을까요? 연결한 슬랙 채널 목록도 지워지고, 이미 가져온 대화는 남아요") && act(() => api(`/teams/${t}/slack`, { method: "DELETE" }), "슬랙 연결을 끊었어요")}>끊기</button>
              : open && <button className="btn sm" onClick={() => act(async () => { const r = await api<{ url: string }>(`/teams/${t}/slack/install`, { method: "POST" }); window.location.href = r.url })}>연결</button>)}
          </span></div>
        <div className="stat"><span>디스코드<span className="sub" style={{ display: "block", margin: 0 }}>{org ? "디스코드 서버 관리 권한이 있어야 해요" : "정리 담당이 연결해요"}</span></span>
          {discord && <span className="tag ok"><Icon n="check" />연결됨</span>}
          {org && discord && <button className="btn ghost sm" onClick={() => confirm("디스코드 연결을 끊을까요? 연결한 디스코드 채널 목록도 지워지고, 이미 가져온 대화는 남아요") && act(() => api(`/teams/${t}/discord`, { method: "DELETE" }), "디스코드 연결을 끊었어요")}>끊기</button>}
          {open && discord === false && <button className="btn sm" onClick={() => act(async () => { const r = await api<{ url: string }>(`/teams/${t}/discord/install`, { method: "POST" }); window.location.href = r.url })}>연결</button>}</div>
      </div>
      {channels.length > 0 && <><h2>가져오는 채널</h2>
      <div className="list">
        {channels.map(c => (
          <div key={c.kind + c.channel} className="stat">
            <span className="sub" style={{ marginTop: 0 }}>{c.kind === "SLACK" ? "슬랙" : "디스코드"} 채널 {c.channel}</span>
            <span style={{ display: "flex", gap: 4 }}>
              <button className="btn sm" disabled={isLocked(team)} onClick={() => confirm("채널에 팀로그를 쓴다고 미리 알렸고, 정리를 위해 대화를 해외 AI 서비스로 보내는 데 동의할까요?") && act(async () => { const r = await api<{ added: number } | null>(`/teams/${t}/channels/${c.kind}/${c.channel}/sync?consent=${UPLOAD_CONSENT}`, { method: "POST" }); toast(r ? `새 메시지 ${r.added}개를 가져왔어요` : "새 메시지가 없어요") })}>가져오기</button>
              {org && <button className="btn sm" onClick={() => act(() => api(`/teams/${t}/channels/${c.kind}/${c.channel}`, { method: "DELETE" }), "채널 연결을 풀었어요")} aria-label={`${c.channel} 연결 해제`}><Icon n="x" /></button>}
            </span>
          </div>
        ))}
      </div></>}
      {open && <h2>채널 ID로 추가</h2>}
      {open && (
        <form className="acts" style={{ marginTop: 0 }} onSubmit={e => { e.preventDefault(); act(() => api(`/teams/${t}/channels`, { body: { kind, channel: ch.trim() } }), "채널을 연결했어요").then(ok => { if (ok) setCh("") }) }}>
          <select className="input" style={{ width: 120 }} value={kind} onChange={e => setKind(e.target.value)} aria-label="종류"><option value="SLACK">슬랙</option><option value="DISCORD">디스코드</option></select>
          <input className="input" style={{ flex: 1, minWidth: 140 }} value={ch} onChange={e => setCh(e.target.value)} placeholder="채널 ID" aria-label="채널 ID" />
          <button className="btn" disabled={!ch.trim()}><Icon n="plus" />연결</button>
        </form>
      )}

      {mineAcc.length > 0 && <>
        <h2>{org ? "아직 연결하지 않은 슬랙·디스코드 계정" : "슬랙·디스코드에서 내 계정 찾기"}</h2>
        <div className="list">
          {mineAcc.map(a => (
            <div key={a.account} className="stat"><span>{a.name} <span className="sub">{a.account.startsWith("slack") ? "슬랙" : "디스코드"}</span></span>
              {org ? <select className="btn sm" aria-label={`${a.name} 계정을 연결할 팀원`} disabled={busy} value="" onChange={e => { const id = e.target.value; if (id) act(() => api(`/teams/${t}/accounts/${encodeURIComponent(a.account)}/link?member=${id}`, { method: "POST" }), "계정을 연결했어요") }}>
                <option value="">연결할 팀원</option>{members.map(m => <option key={m.id} value={m.id}>{m.chatName ?? m.writtenName}</option>)}</select>
                : <button className="btn sm" disabled={busy} onClick={() => act(() => api(`/teams/${t}/accounts/${encodeURIComponent(a.account)}/link`, { method: "POST" }), "내 계정으로 연결했어요")}>이건 나예요</button>}</div>
          ))}
        </div>
      </>}
      {org && linked.length > 0 && <>
        <h2>연결된 슬랙·디스코드 계정</h2>
        <div className="list">
          {linked.map(a => (
            <div key={a.account} className="stat"><span>{a.name} <span className="sub">{a.account.startsWith("slack") ? "슬랙" : "디스코드"}, {a.member}에게 연결</span></span>
              <button className="btn ghost sm" disabled={busy} onClick={() => confirm(`${a.name} 계정 연결을 풀까요? 이미 뺀 메시지는 그대로 빠져 있어요`) && act(() => api(`/teams/${t}/accounts/${encodeURIComponent(a.account)}/link`, { method: "DELETE" }), "연결을 풀었어요")}>연결 풀기</button></div>
          ))}
        </div>
      </>}

      </>}

      {sec === "me" && <>
      <div className="list">
        <Link className="opt" style={{ padding: "0 16px", color: "var(--bad)" }} href={`/me/opt-out?t=${t}`}>내 메시지 빼기</Link>
        <button className="opt" style={{ padding: "0 16px", color: "var(--bad)" }} onClick={() => (org && members.length > 1 && members.filter(m => m.role === "ORGANIZER").length === 1 ? void (setErr("나가기 전에 다른 팀원에게 정리 담당을 맡겨 주세요"), toast("나가기 전에 다른 팀원에게 정리 담당을 맡겨 주세요")) /* R150·R177: 서버가 거절할 걸 미리 */ : true) && confirm("팀에서 나갈까요?\n\n내 메시지와 정리된 결정은 팀에 남아요. 메시지는 나간 뒤에도 뺄 수 있지만, 다른 팀원이 같은 대화 속 이름을 쓰면 정리 담당에게 부탁해야 해요.\n맡은 할 일은 담당자 없음이 되고, 다시 들어오려면 초대 링크로 요청해요") && act(async () => { await api(`/teams/${t}/leave`, { method: "POST" }); forgetLedger() /* R144: 나간 팀의 저장본을 남기지 않는다 */; router.replace("/start") })}>팀 나가기</button>
        <button className="opt" style={{ padding: "0 16px" }} onClick={() => disablePush().catch(() => {}).then(() => api("/auth/logout", { method: "POST" })).then(() => router.replace("/login"), () => alert("로그아웃하지 못했어요. 연결을 확인하고 다시 해 주세요"))}><Icon n="out" />로그아웃</button>
      </div>
      </>}
      {sec === "data" && team && <>
        <h2>가져가기</h2>
        <div className="list">
          <button className="row go" disabled={busy} onClick={exportLedger}>
            <span>결정 장부 내보내기<span className="sub" style={{ display: "block", margin: 0 }}>노션이나 문서에 붙여 넣을 수 있어요</span></span><Icon n="chev" /></button>
          <Link className="row go" href={`/teams/${t}/print`}><span>PDF로 저장<span className="sub" style={{ display: "block", margin: 0 }}>결정과 할 일 표, 인쇄 창에서 저장</span></span><Icon n="chev" /></Link>
        </div>
        <h2>지우는 때</h2>
        {deletionAt ? <p className="sub">삭제가 예약돼서 {new Date(deletionAt).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "long", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })}에 모두 지워요</p> : <>
        <dl className="list kv">
          <div className="row"><dt>원문·인용문</dt><dd>{y(team.rawPurgeOn)}</dd></div>
          <div className="row"><dt>결정·할 일·팀</dt><dd>{y(team.teamPurgeOn)}</dd></div>
        </dl>
        <p className="sub">끝나는 날({day(team.endsOn)}) 기준이에요</p>
        </>}
        {org && !deletionAt && <>
          <h2>끝내기</h2>
          <div className="list">
            {!isEnded(team) && <button className="row go" disabled={busy}
              onClick={() => confirm(`팀을 지금 끝낼까요? 읽기만 할 수 있게 되고, 원문·인용문은 ${y(addDays(kstToday(), 30))}에 지워져요. ${team.extended ? "이미 끝나는 날을 한 번 늘린 팀이라 다시 열 수 없어요" : "끝난 뒤 한 번 끝나는 날을 늘려 다시 열 수 있어요"}`) &&
                act(async () => { await api(`/teams/${t}/end`, { method: "POST" }); refreshTeam?.() }, "팀을 끝냈어요. 이제 읽기 전용이에요") /* R183: 새로고침 대신 팀 정보만 다시 */}>
              <span>팀 끝내기<span className="sub" style={{ display: "block", margin: 0 }}>읽기 전용으로 바꿔요</span></span><Icon n="chev" /></button>}
            <button className="row go" onClick={() => { setTyped(""); setErr(null); setDel(true) }}>
              <span style={{ color: "var(--bad)" }}>팀 삭제<span className="sub" style={{ display: "block", margin: 0, color: "var(--bad)" }}>7일 뒤 모든 기록을 지워요</span></span><Icon n="chev" /></button>
          </div>
        </>}
      </>}

      {del && team && <Sheet label="team-del-title" busy={busy} onClose={() => setDel(false)} fallback={() => head.current}>
        <form onSubmit={async e => { e.preventDefault(); if (nameOk && await act(async () => { await api(`/teams/${t}/deletion`, { method: "POST" }); refreshTeam() }, "삭제를 예약했어요")) setDel(false) }}>
          <h2 id="team-del-title" style={{ marginTop: 0 }}>팀 삭제를 예약할까요?</h2>
          <dl className="list kv">
            <div className="row"><dt>지우는 것</dt><dd>장부·할 일·올린 기록</dd></div>
            <div className="row"><dt>지우는 때</dt><dd>7일 뒤예요. 지우면 되돌릴 수 없어요</dd></div>
            {others > 0 && <div className="row"><dt>그동안</dt><dd>팀원 {others}명에게 알려요</dd></div>}
            <div className="row"><dt>취소</dt><dd>정리 담당 누구나</dd></div>
          </dl>
          <p className="mt">먼저 <button type="button" className="link" onClick={exportLedger}>결정 장부 내보내기</button>로 남겨 두세요</p>
          <div className="field"><label htmlFor="team-del-name">확인하려면 팀 이름 &lsquo;{team.name}&rsquo;{jo(team.name, "을", "를")} 그대로 적어 주세요</label>
            <input id="team-del-name" className="input" value={typed} onChange={e => setTyped(e.target.value)} placeholder={team.name} autoComplete="off" data-autofocus /></div>
          {err && <p className="err" role="alert">{err}</p>}
          <div className="acts">
            <button type="button" className="btn" style={{ flex: 1 }} disabled={busy} onClick={() => setDel(false)}>취소</button>
            <button className="btn danger-fill" style={{ flex: 1 }} disabled={busy || !nameOk}>삭제 예약</button>
          </div>
        </form>
      </Sheet>}

      {out && <Sheet label="team-out-title" busy={busy} onClose={() => setOut(null)} fallback={() => head.current}>
        <h2 id="team-out-title" style={{ marginTop: 0 }}>{out.chatName ?? out.writtenName}님을 팀에서 내보낼까요?</h2>
        <dl className="list kv">
          <div className="row"><dt>결정 장부</dt><dd>바로 볼 수 없어요</dd></div>
          <div className="row"><dt>말·결정</dt><dd>팀 기록에 남아요</dd></div>
          <div className="row"><dt>맡던 할 일</dt><dd>담당자 없음으로</dd></div>
          <div className="row"><dt>그 사람 메시지 빼기</dt><dd>나간 뒤에도 본인이 뺄 수 있어요</dd></div>
          <div className="row"><dt>다시 들어오기</dt><dd>하루 뒤부터 다시 요청할 수 있고, 승인이 필요해요</dd></div>
        </dl>
        {err && <p className="err" role="alert">{err}</p>}
        <div className="acts">
          <button className="btn" style={{ flex: 1 }} disabled={busy} onClick={() => setOut(null)} data-autofocus>취소</button>
          <button className="btn danger-fill" style={{ flex: 1 }} disabled={busy}
            onClick={async () => { if (await act(() => api(`/teams/${t}/members/${out.id}/remove`, { method: "POST" }), "내보냈어요")) setOut(null) }}>내보내기</button>
        </div>
      </Sheet>}
      {view}
      </div>
    </main>
  )
}

/** D1·W7 팀 정보: 이름과 끝나는 날(늘리기는 한 번 30일까지, 당기기는 팀 데이터의 끝내기로) */
function TeamInfo() {
  const team = useTeam()!
  const refreshTeam = useContext(TeamRefresh)
  const { toast, view } = useToast()
  const [name, setName] = useState(team.name)
  const [ends, setEnds] = useState(team.endsOn)
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const [today] = useState(kstToday) // 렌더마다 시계를 읽지 않게
  const ro = isLocked(team)
  const dateRo = !!team.deletionAt || (isEnded(team) && team.extended) // R137: 끝난 팀도 한 번은 늘려 다시 연다
  const max = team.extended ? team.endsOn : addDays(team.endsOn, 30)
  const changed = name.trim() !== team.name || ends !== team.endsOn
  async function save(e: React.FormEvent) {
    e.preventDefault(); if (busy) return
    setBusy(true); setErr(null)
    let renamed = false
    try {
      if (name.trim() !== team.name) { await api(`/teams/${team.id}/name`, { method: "PUT", body: { name: name.trim() } }); renamed = true }
      if (ends !== team.endsOn) await api(`/teams/${team.id}/ends-on`, { method: "PUT", body: { endsOn: ends } })
      setName(name.trim()); toast("팀 정보를 바꿨어요"); refreshTeam() // R105: 다듬어 저장된 이름을 칸에도
    } catch (x) { setErr(`${renamed ? "이름은 바꿨지만 끝나는 날은 못 바꿨어요. " : ""}${(x as Error).message}`); refreshTeam() } finally { setBusy(false) }
  }
  return (
    <form onSubmit={save}>
      <div className="field"><label htmlFor="tn">팀 이름</label><input id="tn" className="input" required maxLength={50} disabled={ro} value={name} onChange={e => setName(e.target.value)} /></div>
      <div className="field"><label htmlFor="te">팀이 끝나는 날</label><input id="te" className="input" type="date" required disabled={dateRo} min={today} max={max} value={ends} onChange={e => setEnds(e.target.value)} aria-describedby="te-help" />
        <p className="help" id="te-help">{team.extended ? "끝나는 날은 이미 한 번 늘렸어요. 앞당길 수는 있어요" : "한 번, 30일까지 늘릴 수 있어요"}. 원문은 끝난 다음 날부터 30일 뒤 지워요</p></div>
      {err && <p className="err" role="alert">{err}</p>}
      {!dateRo && <button className="btn primary block mt2" disabled={busy || !changed || !name.trim()}>{busy ? "저장하는 중" : "저장"}</button>}
      {view}
    </form>
  )
}
