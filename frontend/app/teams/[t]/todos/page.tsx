"use client"
import { useCallback, useEffect, useRef, useState } from "react"
import { useParams } from "next/navigation"
import { addDays, api, arrowKeys, day, kstToday, useMedia, type Decision, type Member, type Todo } from "@/lib/api"
import { TodoTable } from "@/components/TodoTable"
import { useTeam } from "@/components/team"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

/** 이번 주 마지막 날(일요일, KST) */
const sunday = () => { const d = kstToday(); return addDays(d, (7 - new Date(`${d}T00:00:00Z`).getUTCDay()) % 7) }

/** B12 내 할 일 + B17 약속 보드 */
export default function Todos() {
  const { t } = useParams<{ t: string }>()
  const team = useTeam()
  const [mine, setMine] = useState(true)
  useEffect(() => { if (new URLSearchParams(window.location.search).get("all")) Promise.resolve().then(() => setMine(false)) }, []) // CR#90: 검색에서 고른 남의 일도 보이게 팀 전체로
  const [items, setItems] = useState<Todo[] | null>(null)
  const [err, setErr] = useState<string | null>(null)

  const [members, setMembers] = useState<Member[]>([])
  const ro = !!team?.ended || !!team?.deletionAt // 끝난 팀·삭제 예약된 팀은 읽기만(서버 requireOpen과 같게)
  const org = team?.role === "ORGANIZER" && !ro
  const loadMembers = useCallback(() => api<Member[]>(`/teams/${t}/members`).then(setMembers).catch(() => {}), [t])
  useEffect(() => { loadMembers() }, [loadMembers])
  const load = useCallback(() => api<Todo[]>(`/teams/${t}/board`).then(x => { setItems(x); return true }).catch(e => { setErr(e.message); return false }), [t])
  useEffect(() => { load() }, [load])
  // 다시 확인 이유(걸린 결정)와 기준 시각
  const [ds, setDs] = useState<Decision[] | null>(null) // R156: 받기 전(null)에는 "바뀌었어요"라고 하지 않는다
  const [dsFail, setDsFail] = useState(false)
  const [until, setUntil] = useState<string | null>(null)
  useEffect(() => {
    api<Decision[]>(`/teams/${t}/decisions`).then(setDs).catch(() => setDsFail(true))
    api<{ coveredUntil: string | null }>(`/teams/${t}/sources/until`).then(x => setUntil(x.coveredUntil)).catch(() => {})
  }, [t])

  // 한 번에 하나만(끝냄·내가 할게요·담당 지정 연타로 두 번째가 오류 나지 않게)
  const acting = useRef(false); const [busy, setBusy] = useState(false)
  // R84: 누른 줄이 다른 칸으로 옮겨지면 결과를 읽어 주고, 사라진 버튼 대신 제목으로 포커스
  const [said, setSaid] = useState("")
  async function act(fn: () => Promise<unknown>, msg = "") {
    if (acting.current) return false
    acting.current = true; setBusy(true); setErr(null); setSaid("")
    try {
      await fn(); if (await load()) setSaid(msg) // R91: 목록을 못 받았으면 옮겼다고 읽어 주지 않는다
      requestAnimationFrame(() => { if (!document.activeElement || document.activeElement === document.body) document.querySelector<HTMLElement>("main h1")?.focus() })
      return true
    } catch (x) { setErr((x as Error).message); window.scrollTo({ top: 0 }); loadMembers(); load(); return false } finally { acting.current = false; setBusy(false) } // R84: 나간 팀원이 담당 목록에 남지 않게
  }
  const me = team?.memberId
  const wide = useMedia("(min-width:1024px)")
  const myName = members.find(m => m.id === me)
  const all = items ?? []
  const view = mine ? all.filter(x => x.ownerId != null && x.ownerId === me && !x.ownerLeft) : all
  const unowned = all.filter(x => x.ownerId == null && !x.ownerLeft && !x.done).length
  const today = kstToday(), sun = sunday()

  // 직접 추가: 내 할 일에서는 나에게, 팀 전체에서는 정리 담당이 담당을 고른다
  const [adding, setAdding] = useState(false)
  const [task, setTask] = useState(""); const [due, setDue] = useState(""); const [owner, setOwner] = useState("")
  const [formErr, setFormErr] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const opener = useRef<HTMLButtonElement>(null)
  // 폼이 닫히면 '추가' 버튼으로 포커스를 돌린다(폼이 사라지며 포커스를 잃지 않게)
  const close = () => { setAdding(false); setFormErr(null); requestAnimationFrame(() => opener.current?.focus()) }
  async function add(e: React.FormEvent) {
    e.preventDefault()
    if (saving) return
    setSaving(true); setFormErr(null)
    const memberId = mine ? me : owner ? Number(owner) : null
    try { await api(`/teams/${t}/todos`, { body: { task, due: due || null, memberId } }); setTask(""); setDue(""); await load(); close() }
    catch (x) { setFormErr((x as Error).message); loadMembers() } finally { setSaving(false) }
  }

  // 서버(LocalDate.plusYears)와 같은 달력 연도: 2월 29일은 없는 해에 28일로
  const addYears = (d: string, n: number) => { const [y, m, dd] = d.split("-").map(Number); const day = m === 2 && dd === 29 && new Date(Date.UTC(y + n, 1, 29)).getUTCMonth() !== 1 ? 28 : dd; return `${y + n}-${String(m).padStart(2, "0")}-${String(day).padStart(2, "0")}` }
  const why = (x: Todo) => {
    const d = ds?.find(y => y.id === x.decisionId)
    return ds === null && !dsFail ? "걸린 결정을 불러오는 중이에요" : d ? `${d.topic}: ${d.value}${d.status === "NEEDS_CHECK" ? " (확인 필요)" : ""}` : dsFail ? "걸린 결정을 불러오지 못했어요" : "걸린 결정이 바뀌었어요"
  }
  const row = (x: Todo, reason = false) => {
    const own = x.ownerId != null && x.ownerId === me
    const late = !x.done && !!x.due && x.due < today
    return (
      <div key={x.id} className="todo">
        <button className={`box${x.done ? " on" : ""}`} role="checkbox" aria-checked={x.done} aria-label={`${x.task} 끝냄`} disabled={!own || ro} aria-busy={busy || undefined}
          onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/done`, { method: "PUT", body: { done: !x.done } }), x.done ? "끝냄을 풀었어요" : "끝낸 일로 옮겼어요")}>
          <span>{x.done && <Icon n="check" />}</span>
        </button>
        <div style={{ flex: "1 1 160px", minWidth: 0 }}>
          <div className={x.done ? "done-t" : undefined} style={{ fontSize: 16, lineHeight: 1.5, overflowWrap: "anywhere" }}>{x.task}</div>
          <div className="due">{x.due ? `${day(x.due)}까지` : "날짜 없음"}
            {late && <span className="tag warn" style={{ marginLeft: 6 }}>마감 지남</span>}
            {x.recheck && !x.done && !reason && <span className="tag warn" style={{ marginLeft: 6 }}>다시 확인</span>}</div>
          {reason && x.recheck && <div className="tag warn mt" style={{ whiteSpace: "normal", borderRadius: 8, padding: "4px 8px" }}>{why(x)}</div>}
          {(org || own) && !ro && !x.done && ( // R182: 좁은 화면에서도 마감을 바꿀 수 있게(서버는 정리 담당·맡은 사람만 허용)
            <input type="date" className="input mt" key={x.due ?? ""} defaultValue={x.due ?? ""} disabled={busy} style={{ minHeight: 44, width: "auto", maxWidth: "100%" }} aria-label={`${x.task} 마감 날짜`}
              onChange={e => { const v = e.target.value; if (v && !/^\d{4}-\d{2}-\d{2}$/.test(v)) return; act(() => api(`/teams/${t}/todos/${x.id}/due`, { method: "PUT", body: { due: v || null } }), v ? `마감을 ${day(v)}로 바꿨어요` : "마감을 지웠어요") }} />
          )}
          {org && !x.done && !mine && (
            <select className="input mt" disabled={ro} style={{ minHeight: 44, width: "auto", maxWidth: "100%" }} aria-label={`${x.task} 담당 지정`} value={x.ownerId ?? ""}
              onChange={e => { const id = e.target.value ? Number(e.target.value) : null; const who = members.find(m => m.id === id); act(() => api(`/teams/${t}/todos/${x.id}/owner`, { method: "PUT", body: { memberId: id } }), who ? `${who.chatName ?? who.writtenName}님 담당으로 옮겼어요` : "담당자 없음으로 옮겼어요") }}>
              <option value="">담당자 없음</option>
              {members.map(m => <option key={m.id} value={m.id}>{m.chatName ?? m.writtenName}</option>)}
            </select>
          )}
        </div>
        {!org && !ro && x.ownerId == null && !x.ownerLeft && !x.done && <button className="btn sm" disabled={busy} onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/claim`, { method: "POST" }), "내 할 일에 넣었어요")}>내가 할게요</button>}
        {own && !ro && !x.done && <button className="btn ghost sm" onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/release`, { method: "POST" }), "담당자 없음으로 옮겼어요")}>내 일이 아니에요</button>}
      </div>
    )
  }

  // B12 내 할 일: 다시 확인 → 이번 주(지난 마감 포함) → 그 뒤 → 날짜 없음 → 끝낸 일
  const open = view.filter(x => !x.done)
  const mineGroups: [string, Todo[], boolean][] = [
    ["다시 확인해 주세요", open.filter(x => x.recheck), true],
    ["이번 주", open.filter(x => !x.recheck && x.due && x.due <= sun), false],
    ["그 뒤", open.filter(x => !x.recheck && x.due && x.due > sun), false],
    ["날짜 없음", open.filter(x => !x.recheck && !x.due), false],
    ["끝낸 일", view.filter(x => x.done), false],
  ]
  // B17 팀 전체: 사람별(끝낸 일은 그 사람 아래), 나간 팀원, 담당자 없음은 맨 아래
  const teamGroups = () => {
    const m = new Map<string, Todo[]>()
    for (const x of view) { const k = x.ownerLeft ? "left" : String(x.ownerId ?? "none"); const g = m.get(k); if (g) g.push(x); else m.set(k, [x]) }
    const rank = (k: string) => k === "none" ? 3 : k === "left" ? 2 : k === String(me) ? 0 : 1
    return [...m.entries()].sort(([a, x], [b, y]) => rank(a) - rank(b) || (x[0].ownerName ?? "").localeCompare(y[0].ownerName ?? "", "ko"))
      .map(([k, v]) => [k, v[0].ownerLeft ? "나간 팀원" : v[0].ownerName ?? "담당자 없음", [...v.filter(x => !x.done), ...v.filter(x => x.done)]] as const)
  }

  return (
    <main id="main" className={`body${wide && !mine ? " wide-todos" : ""}`}>
      {mine ? <>
        <h1 className="mt" tabIndex={-1}>{myName ? `${myName.chatName ?? myName.writtenName}님 할 일` : "내 할 일"}</h1>
        {until && <p className="sub">{day(until)} {until.slice(11, 16)} 대화까지</p>}
      </> : <h1 className="mt" tabIndex={-1}>할 일</h1>}
      <p role="status" className="sr-only">{said}</p>
      <div className="seg" role="radiogroup" aria-label="할 일 보기" onKeyDown={arrowKeys}>
        <button role="radio" aria-checked={mine} tabIndex={mine ? 0 : -1} className={mine ? "on" : ""} onClick={() => { setMine(true); setAdding(false) }}>내 할 일</button>
        <button role="radio" aria-checked={!mine} tabIndex={mine ? -1 : 0} className={!mine ? "on" : ""} onClick={() => { setMine(false); setAdding(false) }}>팀 전체</button>
      </div>
      {err && (items === null ? <LoadError msg={err} retry={() => { setErr(null); load() }} /> : <p className="err" role="alert">{err}</p>)}
      {items === null && !err && <><div className="skel" /><div className="skel" /></>}
      {!mine && items && view.length > 0 && !ro && <p className="sub">끝냄은 맡은 사람만 눌러요</p>}
      {items && view.length === 0 && <div className="empty"><p>{mine ? "맡은 할 일이 없어요" : "아직 할 일이 없어요"}</p>{mine && myName && !myName.chatName && <p className="sub">정리 담당이 내 대화 속 이름을 이으면 대화에서 맡은 일이 여기 보여요</p>}{mine && org && items.length > 0 && <button className="btn mt" onClick={() => { setMine(false); setAdding(false); requestAnimationFrame(() => document.querySelector<HTMLElement>("main h1")?.focus()) }}>팀 전체 할 일 {items.length}개 보기</button>}</div>} {/* R94: 정리 담당은 여기서 담당을 정하러 간다 */}
      {mine ? mineGroups.filter(([, xs]) => xs.length > 0).map(([name, xs, reason]) => (
        <section key={name}><h2>{name}</h2><div className="list">{xs.map(x => row(x, reason))}</div></section>
      )) : wide ? items && <TodoTable t={t} items={all} members={members} ds={ds ?? []} me={me} org={org} ro={ro} act={act} reload={load} /> : teamGroups().map(([k, name, xs]) => (
        <section key={k}><h2>{name}</h2><div className="list">{xs.map(x => row(x))}</div></section>
      ))}

      {!ro && items && (adding ? (
        <form className="list mt" style={{ padding: "var(--s4)" }} onKeyDown={e => { if (e.key === "Escape") e.currentTarget.querySelector<HTMLButtonElement>(".btn.ghost")?.click() }} onSubmit={add}>
          <div className="field" style={{ marginTop: 0 }}><label htmlFor="task">{mine ? "빠진 내 일" : "할 일"}</label>
            <input id="task" className="input" value={task} onChange={e => setTask(e.target.value)} maxLength={200} required autoFocus disabled={saving} /></div>
          <div className="field"><label htmlFor="due">마감일 (없으면 비워 두세요)</label>
            <input id="due" type="date" className="input" value={due} onChange={e => setDue(e.target.value)} min={addYears(today, -1)} max={addYears(today, 5)} disabled={saving} /></div>
          {!mine && <div className="field"><label htmlFor="owner">담당</label>
            <select id="owner" className="input" disabled={saving} value={owner} onChange={e => setOwner(e.target.value)}>
              <option value="">담당자 없음</option>
              {members.map(m => <option key={m.id} value={m.id}>{m.chatName ?? m.writtenName}</option>)}
            </select></div>}
          {formErr && <p className="err" role="alert">{formErr}</p>}
          <div className="acts"><button className="btn primary sm" disabled={!task.trim() || saving}>추가</button><button type="button" className="btn ghost sm" onClick={close} disabled={saving}>취소</button></div>
        </form>
      ) : (
        <div className="acts">
          {(mine || org) && <button ref={opener} className="btn sm" onClick={() => setAdding(true)}>{mine ? "빠진 내 일 추가" : "할 일 추가"}</button>}
          {mine && unowned > 0 && <button className="btn sm" onClick={() => { setMine(false); setAdding(false); requestAnimationFrame(() => document.querySelector<HTMLElement>("main h1")?.focus()) }}>담당자 없는 일 {unowned}개 보기</button>}
        </div>
      ))}
    </main>
  )
}
