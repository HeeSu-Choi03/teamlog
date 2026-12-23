"use client"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import Link from "next/link"
import { useParams } from "next/navigation"
import { addDays, api, ApiError, downloadLedger, day, isEnded, isLocked, kstToday, ledgerEpoch, saveLedger, useOnline, type Decision, type Member, type Quote, type Todo } from "@/lib/api"
import { useTeam } from "@/components/team"
import { DecisionDetail } from "@/components/DecisionDetail"
import { Icon } from "@/components/Icon"
import { AnswerCard, Hi } from "@/components/AnswerCard"
import { LoadError } from "@/components/LoadError"

const md = (s: string) => `${Number(s.slice(5, 7))}/${Number(s.slice(8, 10))}`
const LABEL = { NEEDS_CHECK: "확인 필요", AI_CONFIDENT: "AI 정리", CONFIRMED: "확인됨" } as const

/** B6 결정 장부 + B10 검색 + B16 물어보기 */
export default function Ledger() {
  const { t } = useParams<{ t: string }>()
  const team = useTeam()
  const [ds, setDs] = useState<Decision[] | null>(null)
  // B3c '빈틈 그대로 정리'로 빠진 기간
  const [gaps, setGaps] = useState<{ from: string; to: string }[]>([])
  const [err, setErr] = useState<string | null>(null)
  const [exportErr, setExportErr] = useState<string | null>(null)
  const [exporting, setExporting] = useState(false)
  // 실패하면 오류 JSON이 파일로 받아지지 않게 먼저 받아 본다
  async function download() {
    setExportErr(null); setExporting(true)
    try { await downloadLedger(t, team?.name) } catch { setExportErr("내보내지 못했어요. 잠시 뒤 다시 해 주세요") } finally { setExporting(false) }
  }
  const [f, setF] = useState<"all" | "check" | "changed" | "mine">("all")
  const [q, setQ] = useState("")
  type Answer = { text: string; decisionIds: number[]; error?: boolean }
  const [answer, setAnswer] = useState<Answer | null>(null)
  const askNo = useRef(0)
  const [asking, setAsking] = useState(false)
  const [pending, setPending] = useState(0)
  // W3: 넓은 화면(1280px~)은 목록 오른쪽에 상세
  const [wide, setWide] = useState(false)
  const [sel, setSel] = useState<number | null>(null)
  useEffect(() => {
    const m = window.matchMedia("(min-width:1280px)")
    const on = () => setWide(m.matches); on(); m.addEventListener("change", on); return () => m.removeEventListener("change", on)
  }, [])

  // 끊겼을 때 보여 줄 마지막 장부(탭을 닫으면 지워지게 sessionStorage)
  const [savedAt, setSavedAt] = useState<number | null>(null)
  const online = useOnline()
  const load = useCallback(() => { const since = ledgerEpoch(); return api<Decision[]>(`/teams/${t}/decisions`).then(x => {
    setDs(x); setSavedAt(null); setErr(null)
    saveLedger(`ledger:${t}`, { at: Date.now(), ds: x }, since)
  }).catch(e => {
    // 서버가 답했으면(권한 없음 등) 저장본은 버리고, 닿지 못했을 때만 저장본을 보여 준다
    if (e instanceof ApiError) { sessionStorage.removeItem(`ledger:${t}`); setErr(e.message); return }
    try {
      const v = JSON.parse(sessionStorage.getItem(`ledger:${t}`) ?? "null")
      if (v) { setDs(v.ds); setSavedAt(v.at); return }
    } catch {}
    setErr("인터넷 연결을 확인해 주세요")
  }) }, [t])
  useEffect(() => { load() }, [load, online]) // 끊기면 저장본으로, 다시 이어지면 새로
  useEffect(() => { if (online) api<{ from: string; to: string }[]>(`/teams/${t}/gaps`).then(setGaps).catch(() => {}) }, [t, online]) // 받지 못하면 전에 받은 것을 그대로
  // B6m 팀원: 확인 필요는 목록에서 빼고 '이거 맞아요?' 카드 한 장으로(모르겠어요는 이 탭에서만 넘김)
  const member = !!team && team.role !== "ORGANIZER"
  const hide = member && !isLocked(team) // 끝난 팀은 확인할 수 없으니 팀원에게도 모두 보인다
  const [until, setUntil] = useState<string | null>(null)
  const [mine, setMine] = useState(0)
  const [myDs, setMyDs] = useState<number[]>([]) // '내 관련': 내 할 일이 걸린 결정
  const [skip, setSkip] = useState<number[]>([])
  const [joined, setJoined] = useState<number | null>(null) // A7 빈 팀 홈의 팀원 줄
  const empty = ds?.length === 0
  useEffect(() => { if (empty && team?.role === "ORGANIZER") api<Member[]>(`/teams/${t}/members`).then(m => setJoined(m.length)).catch(() => {}) }, [empty, team?.role, t])
  // sessionStorage는 브라우저에만 있어 첫 렌더 뒤에 읽는다(ledger: 접두어라 로그아웃 때 같이 지워진다)
  useEffect(() => { try { setSkip(JSON.parse(sessionStorage.getItem(`ledger:skip:${t}`) ?? "[]")) } catch {} }, [t]) // eslint-disable-line react-hooks/set-state-in-effect
  useEffect(() => {
    api<{ coveredUntil: string | null }>(`/teams/${t}/sources/until`).then(x => setUntil(x.coveredUntil)).catch(() => {})
    api<Todo[]>(`/teams/${t}/board?mine=true`).then(x => { setMine(x.filter(i => !i.done).length); setMyDs(x.flatMap(i => i.decisionId && !i.done ? [i.decisionId] : [])) /* CR#95: 끝낸 일은 내 관련에서 뺀다 */ }).catch(() => {})
  }, [t])
  const unsure = (ds ?? []).filter(d => d.status === "NEEDS_CHECK")
  const q1 = hide && !savedAt ? unsure.find(d => !skip.includes(d.id)) : undefined
  // R81: 카드에도 근거 한 줄(누가 언제 한 말인지 보고 '맞아요'를 누르게)
  const [q1Ev, setQ1Ev] = useState<{ id: number; q: Quote | null } | null>(null)
  const q1Id = q1?.id
  useEffect(() => {
    if (q1Id == null) return
    let live = true
    api<Quote[]>(`/teams/${t}/decisions/${q1Id}/evidence`).then(x => { if (live) setQ1Ev({ id: q1Id, q: x[0] ?? null /* R184: 서버가 최신순으로 준다 */ }) }).catch(() => {})
    return () => { live = false }
  }, [t, q1Id])
  const ev1 = q1Ev && q1Ev.id === q1Id ? q1Ev.q : null
  const focusNext = () => requestAnimationFrame(() => (document.getElementById("q1") ?? document.querySelector<HTMLElement>("[role=search] input"))?.focus())
  const [qBusy, setQBusy] = useState(false)
  const [rev, setRev] = useState(0) // CR#95: 카드에서 확인하면 열린 상세도 다시 받는다
  async function sure(d: Decision, focus = true) {
    setQBusy(true)
    try { await api(`/teams/${t}/decisions/${d.id}/confirm`, { body: { value: d.value, expected: d.value } }); await load(); if (d.id === cur?.id) setRev(n => n + 1); /* R147: 열린 상세가 그 결정일 때만 다시 받는다 */ if (focus) focusNext(); else requestAnimationFrame(() => document.querySelector<HTMLElement>(".warn .acts .btn")?.focus() ?? focusNext()) }
    // 목록을 다시 받아도(load가 err를 비움) 확인 실패 안내는 남긴다
    catch (x) { const m = x instanceof ApiError ? x.message : "인터넷 연결을 확인해 주세요"; await load(); setErr(m) } finally { setQBusy(false) }
  }
  function later(id: number) { const n = [...skip, id]; setSkip(n); try { sessionStorage.setItem(`ledger:skip:${t}`, JSON.stringify(n)) } catch {} focusNext() }
  useEffect(() => { if (team?.role === "ORGANIZER" || team?.anyoneApproves) api<Member[]>(`/teams/${t}/pending`).then(p => setPending(p.length)).catch(() => {}) }, [t, team?.role, team?.anyoneApproves])

  // 팀원은 어긋난 말이 없으면 '바뀌었을 수 있어요' 칩이 사라지므로 전체로
  const myShown = (ds ?? []).filter(d => !(hide && d.status === "NEEDS_CHECK") && myDs.includes(d.id)).length // CR#95: 보이는 것만 센다
  const fe = f === "mine" && !myShown ? "all" : hide && f === "check" && !(ds ?? []).some(d => d.status === "CONFIRMED" && d.proposed) ? "all" : f
  const shown = useMemo(() => (ds ?? []).filter(d => !(hide && d.status === "NEEDS_CHECK") &&
    (fe === "all" || (fe === "check" && (d.status === "NEEDS_CHECK" || d.proposed)) || (fe === "changed" && d.history.length > 1) || (fe === "mine" && myDs.includes(d.id))) &&
    (!q.trim() || q.trim().toLowerCase().split(/\s+/).every(w => `${d.topic} ${d.value} ${d.history.at(-2) ?? ""}`.toLowerCase().includes(w))) /* R96: 낱말마다 따로 찾는다 */), [ds, fe, q, hide, myDs])
  const cur = wide ? ((ds ?? []).find(x => x.id === sel) ?? shown[0]) : undefined // 고른 결정은 필터에서 빠져도 그대로 둔다
  // W3 키보드: J·K 이동, Y 맞아요, E 고치기. R88: 목록 줄이나 상세에 포커스가 있을 때만(WCAG 2.1.4, 음성 입력이 잘못 누르지 않게)
  useEffect(() => {
    if (!wide) return
    const key = (e: KeyboardEvent) => {
      const el = e.target instanceof Element ? e.target : null
      if (!el?.closest("a.row, #detail")) return
      if (e.repeat || e.metaKey || e.ctrlKey || e.altKey || e.isComposing || el?.closest("input, textarea, select, [contenteditable], [role=textbox], [role=combobox], [role=dialog]") || document.querySelector("dialog[open]")) return
      const k = e.key.toLowerCase()
      if (k === "j" || k === "k") {
        const i = shown.findIndex(d => d.id === cur?.id), n = shown[Math.min(shown.length - 1, Math.max(0, i + (k === "j" ? 1 : -1)))]
        if (n) { e.preventDefault(); setSel(n.id); document.querySelector<HTMLElement>(`a.row[href$="/d/${n.id}"]`)?.focus() }
      } else if (k === "y" || k === "e") {
        const b = [...document.querySelectorAll<HTMLButtonElement>("#detail .foot button")].find(x => x.textContent?.includes(k === "y" ? "맞아요" : "고치기"))
        if (b && !b.disabled) { e.preventDefault(); b.click() }
      }
    }
    window.addEventListener("keydown", key); return () => window.removeEventListener("keydown", key)
  }, [wide, shown, cur])
  const clashes = (ds ?? []).filter(d => d.status === "CONFIRMED" && d.proposed) // B6: 확인된 결정과 다른 말이 새로 나옴
  const clash = clashes[0]
  const count = (k: typeof f) => (ds ?? []).filter(d => !(hide && d.status === "NEEDS_CHECK")).filter(d => k === "all" || (k === "check" ? d.status === "NEEDS_CHECK" || d.proposed : k === "mine" ? myDs.includes(d.id) : d.history.length > 1)).length

  // B10: 검색어가 있으면 할 일도 함께 찾는다(처음 한 번만 받아 둔다)
  const [todos, setTodos] = useState<Todo[] | null>(null)
  const [todoErr, setTodoErr] = useState(false) // CR#90: 할 일을 못 받으면 "없음"이 아니라 실패로 알리고 다시 받을 수 있게
  const wantTodos = q.trim().length > 0 && todos === null && !todoErr
  useEffect(() => { if (wantTodos) api<Todo[]>(`/teams/${t}/board`).then(setTodos).catch(() => setTodoErr(true)) }, [wantTodos, t])
  const todoHits = q.trim() ? (todos ?? []).filter(x => q.trim().toLowerCase().split(/\s+/).every(w => x.task.toLowerCase().includes(w))) /* 결정 검색과 같게 낱말마다 */ : []

  async function ask(e: React.FormEvent) {
    e.preventDefault(); if (!q.trim()) return
    setAsking(true); setAnswer(null)
    const n = ++askNo.current // 늦게 온 옛 질문의 답이 고친 검색어 위에 뜨지 않게
    try { const a = await api<Answer>(`/teams/${t}/ask`, { body: { question: q } }); if (n === askNo.current) { if (a.decisionIds.some(id => !ds?.some(d => d.id === id))) await load().catch(() => {}); if (n === askNo.current) setAnswer(a) } } // R173: 장부를 먼저 받아 "장부에 없어요"가 잠깐 뜨지 않게 // CR#90: 그사이 생긴 결정이면 장부를 다시 받아 카드에 보인다
    catch (x) { if (n === askNo.current) setAnswer({ text: (x as Error).message, decisionIds: [], error: true }) } finally { if (n === askNo.current) setAsking(false) } // R91: 옛 질문이 끝나도 새 질문의 진행 표시는 그대로
  }

  return (
    <main id="main" className="body">
      <h1 className="sr-only">결정</h1>
      {pending > 0 && !isLocked(team) && (team?.role === "ORGANIZER" || team?.anyoneApproves) && <div className="info"><span>들어오려는 사람 <b>{pending}명</b>이 승인을 기다려요</span><Link className="btn primary sm" href={`/teams/${t}/team?s=members`}>승인하러 가기</Link></div>}
      {gaps.map(g => <div key={g.from} className="info mt"><span>{md(g.from)}~{md(g.to)} 대화가 빠졌어요</span></div>)}
      {isEnded(team) && <>
        <button className="btn primary block mt" onClick={download} disabled={exporting}>{exporting ? "내보내는 중" : "결정 장부 내보내기"}</button>
        {exportErr && <p className="err" role="alert">{exportErr}</p>}
      </>}
      {until && <p className="sub mt">{day(until)} {until.slice(11, 16)} 대화까지</p>}
      {q1 && <section className="info" style={{ display: "block" }} aria-labelledby="q1">
        <h2 id="q1" tabIndex={-1} style={{ margin: 0, fontSize: 16, color: "var(--ink)" }}>이거 맞아요?</h2>
        <p style={{ margin: "4px 0 0", overflowWrap: "anywhere" }}>{q1.topic}: {q1.value} <span style={{ color: "var(--ink-2)", fontSize: 14 }}>(AI 추정)</span></p>
        {ev1 && <p className="sub" style={{ margin: "6px 0 0", overflowWrap: "anywhere" }}>{day(ev1.at)} {ev1.at.slice(11, 16)}, {ev1.author}: {Array.from(ev1.body).length > 80 ? `${Array.from(ev1.body).slice(0, 80).join("")}…` : ev1.body}</p>}
        <div className="acts">
          <button className="btn primary sm" disabled={qBusy} onClick={() => sure(q1)}>맞아요</button>
          <Link className="btn sm" href={`/teams/${t}/d/${q1.id}?fix=1`}>아니에요</Link>
          <button className="btn ghost sm" onClick={() => later(q1.id)}>모르겠어요</button>
        </div>
      </section>}
      {member && mine > 0 && <p className="sub mt">내 할 일 {mine}개는 <Link href={`/teams/${t}/todos`}>할 일 탭</Link>에 있어요</p>}
      <form onSubmit={ask} className="search mt" role="search">
        <Icon n="search" />
        <input aria-label="찾거나 물어보기" value={q} onChange={e => { setQ(e.target.value); setAnswer(null); askNo.current++; setAsking(false) }} placeholder="찾거나 물어보기 (예: 발표 언제예요?)" maxLength={200} />
        {q.trim() && <button className="btn ghost sm" disabled={asking}>{asking ? "찾는 중" : "물어보기"}</button>}
      </form>
      <div aria-live="polite">{answer && <AnswerCard t={t} answer={answer} ds={ds ?? []} hide={hide} />}</div>

      <div className="chips" role="group" aria-label="결정 거르기">
        {([["all", "전체"], ["check", hide ? "바뀌었을 수 있어요" : "확인 필요"], ["changed", "바뀐 것"], ["mine", "내 관련"]] as const).filter(([k]) => (!hide || k !== "check" || clashes.length > 0) && (k !== "mine" || myShown > 0)).map(([k, l]) =>
          <button key={k} aria-pressed={fe === k} className={`chip${fe === k ? " on" : ""}`} onClick={() => setF(k)}>{l} {ds ? count(k) : ""}</button>)}
      </div>


      {clash && (
        <div className="warn mt">
          <div className="topic">결정과 어긋난 말</div>
          <p style={{ marginTop: 4, overflowWrap: "anywhere" }}>{clash.topic}: 대화에서 &ldquo;{clash.proposed}&rdquo;</p>
          <p style={{ overflowWrap: "anywhere" }}>확인된 결정 <b>{clash.value}</b></p>
          <div className="acts"><Link className="btn sm" href={`/teams/${t}/d/${clash.id}`} onClick={e => { if (wide) { e.preventDefault(); setSel(clash.id) } }}>결정 보기</Link>
            {!isLocked(team) && !savedAt && <button className="btn ghost sm" disabled={qBusy} onClick={() => sure(clash, false)}>괜찮아요</button>}
            {clashes.length > 1 && <button className="btn ghost sm" onClick={() => setF("check")}>외 {clashes.length - 1}건 보기</button>}</div>
        </div>
      )}

      {savedAt && <p className="sub mt">{day(new Date(savedAt + 9 * 36e5).toISOString())} {new Date(savedAt + 9 * 36e5).toISOString().slice(11, 16)}까지 받은 내용이에요. 인터넷에 다시 연결되면 확인하고 고칠 수 있어요</p>}
      {err && (ds === null ? <LoadError msg={err} retry={() => { setErr(null); load() }} /> : <p className="err" role="alert">{err}</p>)}
      {ds === null && !err && <><div className="skel" /><div className="skel" /></>}
      {ds && ds.length === 0 && (
        <div className="empty">
          <p>아직 정리된 결정이 없어요</p>
          {!isLocked(team) && <><p className="sub">{team?.uploadsFrom == null
            ? (team?.role === "ORGANIZER" ? "단톡방에 팀로그를 먼저 알리고, 6시간 뒤부터 대화를 올릴 수 있어요" : "정리 담당이 단톡방에 알린 뒤 대화를 올릴 수 있어요")
            : new Date(team.uploadsFrom) > new Date()
              ? `${new Date(team.uploadsFrom).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "long", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })}부터 단톡 대화를 올릴 수 있어요. 회의 기록은 지금 올려도 돼요`
              : "단톡방 대화를 올리면 바뀐 결정을 모아 드려요"}</p>
          <div className="acts mt" style={{ justifyContent: "center" }}>
            {team?.uploadsFrom == null && team?.role === "ORGANIZER" ? <Link className="btn primary" href={`/teams/${t}/notice`}>단톡방에 알리기</Link> /* R94: 알리기 전엔 막힌 올리기 대신 알리기로 */
              : <Link className="btn primary" href={`/teams/${t}/records`}><Icon n="up" />단톡 대화 올리기</Link>}
            <Link className="btn" href={`/teams/${t}/records?m=meeting`}>회의 기록 올리기</Link>
          </div>
          {team?.role === "ORGANIZER" && <p className="sub mt">{joined !== null && <>{joined > 1 ? `들어온 팀원 ${joined - 1}명` : "아직 들어온 팀원이 없어요"}. </>}<Link href={`/teams/${t}/team?s=invite`}>초대 링크 보기</Link></p>}</>}
        </div>
      )}
      {ds && ds.length > 0 && (q.trim() || fe !== "all") && <p role="status" className="sr-only">결정 {shown.length}개</p>}
      {ds && ds.length > 0 && shown.length === 0 && !answer && <div className="empty"><p>{hide && !q.trim() && fe === "all" ? "아직 확인된 결정이 없어요" : todoHits.length > 0 ? "맞는 결정은 없고, 아래 할 일이 맞아요" : "맞는 결정이 없어요"}</p>{q.trim() ? <button className="btn sm" onClick={() => setQ("")}>검색어 지우기</button> : fe !== "all" && <button className="btn sm" onClick={() => setF("all")}>전체 보기</button>}</div>}
      {hide && shown.length > 0 && <h2>지금 유효한 결정</h2>}
      {shown.length > 0 && <div className={cur ? "split mt" : undefined}>
        <div className={cur ? "list" : "list mt"}>
          {shown.map(d => (
            <Link key={d.id} href={`/teams/${t}/d/${d.id}`} className={`row${cur?.id === d.id ? " sel" : ""}`} aria-current={cur?.id === d.id ? "true" : undefined}
              onClick={e => {
                if (!wide || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey || e.button !== 0) return // 새 탭 열기는 그대로
                e.preventDefault(); setSel(d.id)
                if (e.detail === 0) requestAnimationFrame(() => document.getElementById("detail")?.focus()) // 키보드로 고르면 상세로
              }}>
              <div className="topic"><span><Hi text={d.topic} q={q} /></span>
                <span className={`tag${d.proposed && hide ? " warn" : d.status === "CONFIRMED" ? " ok" : d.status === "AI_CONFIDENT" ? " guess" : ""}`}>{d.status === "CONFIRMED" && <Icon n="check" />}{d.proposed ? (hide ? "바뀌었을 수 있어요" : "바뀐 값 확인") : d.status === "CONFIRMED" && d.confirmedBy ? `${d.confirmedBy} 확인` : LABEL[d.status]}</span></div>
              <div className="now"><Hi text={d.value} q={q} /></div>
              {d.history.length > 1 && <div className="was"><span className="sr-only">이전 </span>{d.history[d.history.length - 2]}</div>}
            </Link>
          ))}
        </div>
        {cur && <aside className="pane" id="detail" tabIndex={-1} aria-label="결정 상세"><DecisionDetail key={`${cur.id}:${rev}`} t={t} d={String(cur.id)} embedded onChange={() => { setSel(cur.id); load() }} />
          <p className="help mt2">목록이나 여기를 누른 뒤 <kbd>J</kbd> <kbd>K</kbd> 위아래 이동, <kbd>Y</kbd> 맞아요, <kbd>E</kbd> 고치기</p></aside>}
      </div>}
      {todoErr && q.trim() && <div className="info mt"><span>할 일을 불러오지 못했어요</span><button className="btn sm" onClick={() => setTodoErr(false)}>다시 불러오기</button></div>}
      {todoHits.length > 0 && <section><h2>할 일 {todoHits.length}</h2><div className="list">
        {todoHits.map(x => <Link key={x.id} className="row" href={`/teams/${t}/todos?all=1`}><div style={{ overflowWrap: "anywhere" }}><Hi text={x.task} q={q} /></div>
          <div className="sub" style={{ margin: 0 }}>{x.ownerLeft ? "나간 팀원" : x.ownerName ?? "담당자 없음"}, {x.due ? `${day(x.due)}까지` : "날짜 없음"}{x.done ? ", 끝남" : ""}</div></Link>)}
      </div></section>}
      {unsure.length > 0 && !isLocked(team) && !savedAt && <Link className="btn block mt" href={`/teams/${t}/check`}>{hide ? `AI가 확신하지 못한 결정 ${unsure.length}개 보기` : `확인 필요 ${unsure.length}개 한 장씩 보기`}</Link>}
      {isEnded(team) && <Retention />}
    </main>
  )
}

/** D9 끝난 팀: 언제 무엇이 지워지는지, 정리 담당은 원문을 지우기 전까지 한 번 끝나는 날을 늘릴 수 있다(최대 30일) */
function Retention() {
  const team = useTeam()!
  const [open, setOpen] = useState(false)
  const [to, setTo] = useState("")
  const [saving, setSaving] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const y = (iso: string) => `${iso.slice(0, 4)}년 ${day(iso)}`
  const canExtend = team.role === "ORGANIZER" && !team.extended && kstToday() < team.rawPurgeOn
  const min = [addDays(team.endsOn, 1), kstToday()].sort()[1], max = addDays(team.endsOn, 30)
  async function save(e: React.FormEvent) {
    e.preventDefault(); if (saving) return; setErr(null); setSaving(true) // R91: 두 번 보내지 않게
    try { await api(`/teams/${team.id}/ends-on`, { method: "PUT", body: { endsOn: to } }); window.location.reload() } catch (x) { setErr((x as Error).message); setSaving(false) }
  }
  return (
    <>
      <dl className="list kv mt">
        <div className="row"><dt>원문·인용문 삭제</dt><dd>{y(team.rawPurgeOn)}</dd></div>
        <div className="row"><dt>결정·할 일 삭제</dt><dd>{y(team.teamPurgeOn)}</dd></div>
        <div className="row"><dt>끝나는 날 늘리기</dt><dd>{team.extended ? "이미 늘렸어요" : team.role === "ORGANIZER" ? "1번, 최대 30일" : "정리 담당이 1번, 최대 30일"}</dd></div>
      </dl>
      {canExtend && !open && <button className="btn block mt" onClick={() => { setTo(max); setOpen(true) }}>끝나는 날 늘리기</button>}
      {canExtend && open && min <= max && (
        <form onSubmit={save} className="field">
          <label htmlFor="ends">새 끝나는 날 (최대 {day(max)})</label>
          <input id="ends" type="date" className="input" min={min} max={max} required value={to} onChange={e => setTo(e.target.value)} />
          {err && <p className="err" role="alert">{err}</p>}
          <div className="acts"><button className="btn primary sm" disabled={!to || saving}>늘리기</button><button type="button" className="btn ghost sm" onClick={() => setOpen(false)}>취소</button></div>
        </form>
      )}
    </>
  )
}
