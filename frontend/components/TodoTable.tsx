"use client"
import { useState } from "react"
import Link from "next/link"
import { addYears, api, day, kstToday, type Decision, type Member, type Todo } from "@/lib/api"

type Filter = "open" | "recheck" | "none" | "done"
const daysBetween = (a: string, b: string) => Math.round((Date.parse(b) - Date.parse(a)) / 86400000)

/** W4 넓은 화면 팀 전체 할 일 표: 거르기, 담당·마감 정렬, 정리 담당은 여러 개 골라 담당·마감 한 번에 바꾸기 */
export function TodoTable({ t, items, members, ds, me, org, ro, act, reload }: {
  t: string; items: Todo[]; members: Member[]; ds: Decision[]; me?: number; org: boolean; ro: boolean
  act: (fn: () => Promise<unknown>, msg?: string) => Promise<boolean>
  reload: () => Promise<unknown>
}) {
  const [f, setF] = useState<Filter>("open")
  const [sort, setSort] = useState<{ k: "owner" | "due"; up: boolean }>({ k: "due", up: true })
  const [sel, setSel] = useState<Set<number>>(new Set())
  const [due, setDue] = useState("")
  const [busy, setBusy] = useState(false)
  const [prog, setProg] = useState(0) // R96: 많이 고르면 오래 걸려 몇 개째인지 보인다
  const [bulkErr, setBulkErr] = useState<string | null>(null)
  const [doneMsg, setDoneMsg] = useState("")
  const today = kstToday()

  const live = (x: Todo) => !x.done
  const groups: Record<Filter, Todo[]> = {
    open: items.filter(live),
    recheck: items.filter(x => live(x) && x.recheck),
    none: items.filter(x => live(x) && x.ownerId == null && !x.ownerLeft),
    done: items.filter(x => x.done),
  }
  const name = (x: Todo) => x.ownerLeft ? "나간 팀원" : x.ownerName ?? ""
  const rows = [...groups[f]].sort((a, b) => {
    const d = sort.k === "due" ? (a.due ?? "9999").localeCompare(b.due ?? "9999") : (name(a) || "￿").localeCompare(name(b) || "￿", "ko")
    return (sort.up ? d : -d) || a.id - b.id
  })
  const picked = rows.filter(x => sel.has(x.id))
  const toggle = (id: number) => setSel(s => { const n = new Set(s); if (n.has(id)) n.delete(id); else n.add(id); return n })
  const all = picked.length === rows.length && rows.length > 0
  const pickable = org && !ro && f !== "done" // 끝난 일은 담당을 바꾸면 다시 열려서 묶음 대상에서 뺀다

  async function bulk(path: (x: Todo) => string, body: object) {
    // ponytail: 하나씩 보낸다. 묶음 API는 한 번에 수십 개를 바꾸게 되면
    if (busy) return false
    setBusy(true); setBulkErr(null)
    const left = new Set<number>(); let why = ""
    for (const [i, x] of picked.entries()) { setProg(i + 1); try { await api(path(x), { method: "PUT", body }) } catch (e) { left.add(x.id); why = (e as Error).message } } // 실패해도 나머지는 계속
    await reload() // 다시 불러오기는 끝에 한 번. CR#96: 다른 줄 동작이 진행 중이어도 건너뛰지 않게 act를 거치지 않는다
    setBusy(false)
    setSel(left) // 못 바꾼 일만 골라 둔 채로 남긴다
    if (left.size) { setBulkErr(`${picked.length}개 중 ${picked.length - left.size}개만 바꿨어요. ${why}`); return false }
    // R182: 툴바가 사라져도 결과를 읽어 주고 포커스를 제목으로
    setDoneMsg(`${picked.length}개를 바꿨어요`); requestAnimationFrame(() => document.querySelector<HTMLElement>("main h1")?.focus())
    return true
  }
  const head = (k: "owner" | "due", label: string) => (
    <th aria-sort={sort.k === k ? (sort.up ? "ascending" : "descending") : "none"}>
      <button className="th-sort" onClick={() => setSort(s => ({ k, up: s.k === k ? !s.up : true }))}>{label} <span aria-hidden>{sort.k === k ? (sort.up ? "↑" : "↓") : "↕"}</span></button>
    </th>
  )
  const chip = (k: Filter, label: string) => (
    <button key={k} className={`chip${f === k ? " on" : ""}`} aria-pressed={f === k} onClick={() => { setF(k); setSel(new Set()) }}>{label} {groups[k].length}</button>
  )

  return <>
    <div className="chips mt" role="group" aria-label="할 일 거르기">{chip("open", "진행 중")}{chip("recheck", "다시 확인")}{chip("none", "담당자 없음")}{chip("done", "끝낸 일")}</div>
    <p role="status" className="sr-only">{doneMsg}</p>
    {pickable && picked.length > 0 && (
      <div className="bulk mt" role="toolbar" aria-label={`${picked.length}개 골랐어요`} aria-busy={busy}>
        <span role="status">{busy ? `${picked.length}개 중 ${prog}개째 바꾸는 중` : `${picked.length}개 골랐어요`}</span>
        <select className="input" aria-label="고른 일의 담당자 바꾸기" value="" disabled={busy} onChange={e => e.target.value && bulk(x => `/teams/${t}/todos/${x.id}/owner`, { memberId: e.target.value === "none" ? null : Number(e.target.value) })}>
          <option value="">담당자 바꾸기</option>
          <option value="none">담당자 없음</option>
          {members.map(m => <option key={m.id} value={m.id}>{m.chatName ?? m.writtenName}</option>)}
        </select>
        <input type="date" className="input" aria-label="고른 일의 새 마감일" value={due} min={addYears(today, -1)} max={addYears(today, 5)} onChange={e => setDue(e.target.value)} />
        <button className="btn sm" disabled={!due || busy} onClick={() => bulk(x => `/teams/${t}/todos/${x.id}/due`, { due }).then(ok => { if (ok) setDue("") })}>마감 바꾸기</button>
        <button className="btn ghost sm" onClick={() => { setSel(new Set()); setBulkErr(null) }}>고르기 풀기</button>
        {bulkErr && <p role="alert" style={{ flexBasis: "100%", margin: 0 }}>{bulkErr}</p>}
      </div>
    )}
    {rows.length === 0 ? (items.length > 0 && <div className="empty"><p>해당하는 할 일이 없어요</p></div>) : (
      <div className="list mt" style={{ overflowX: "auto" }} tabIndex={0} role="region" aria-label="할 일 표">
        <table className="tbl">
          <thead><tr>
            {pickable && <th style={{ width: 52 }}><input type="checkbox" aria-label="모두 고르기" checked={all} onChange={() => setSel(all ? new Set() : new Set(rows.map(x => x.id)))} /></th>}
            <th>할 일</th>{head("owner", "담당")}{head("due", "마감")}<th>걸린 결정</th><th>상태</th>
          </tr></thead>
          <tbody>{rows.map(x => {
            const own = x.ownerId != null && x.ownerId === me
            const late = !x.done && x.due && x.due < today ? daysBetween(x.due, today) : 0
            const d = ds.find(y => y.id === x.decisionId)
            return (
              <tr key={x.id} className={sel.has(x.id) ? "on" : undefined}>
                {pickable && <td><input type="checkbox" aria-label={`${x.task} 고르기`} checked={sel.has(x.id)} onChange={() => toggle(x.id)} /></td>}
                <td className={x.done ? "done-t" : undefined} style={{ overflowWrap: "anywhere" }}>{x.task}</td>
                <td className={name(x) ? undefined : "sub"}>{name(x) || "담당자 없음"}</td>
                <td>{x.due ? day(x.due) : <span className="sub">날짜 없음</span>}</td>
                <td className="sub">{d ? <Link href={`/teams/${t}/d/${d.id}`}>{d.topic}</Link> : x.decisionId == null ? "걸린 결정 없음" : ""}</td>
                <td>
                  {late > 0 && <span style={{ color: "var(--bad)" }}>{late}일 지남</span>}
                  {x.recheck && !x.done && <span className="tag warn">다시 확인</span>}
                  {own && !ro && <button className="btn ghost sm" aria-label={`${x.task} ${x.done ? "끝냄 풀기" : "끝냄"}`} onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/done`, { method: "PUT", body: { done: !x.done } }), x.done ? "끝냄을 풀었어요" : "끝낸 일로 옮겼어요")}>{x.done ? "끝냄 풀기" : "끝냄"}</button>}
                  {(!own || ro) && x.done && <span className="sub">끝남</span>}
                  {/* R84: 넓은 화면에서도 맡기·돌려놓기 */}
                  {!org && !ro && x.ownerId == null && !x.ownerLeft && !x.done && <button className="btn sm" aria-label={`${x.task} 내가 할게요`} onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/claim`, { method: "POST" }), "내 할 일에 넣었어요")}>내가 할게요</button>}
                  {own && !ro && !x.done && <button className="btn ghost sm" aria-label={`${x.task} 내 일이 아니에요`} onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/release`, { method: "POST" }), "담당자 없음으로 옮겼어요")}>내 일이 아니에요</button>}
                </td>
              </tr>
            )
          })}</tbody>
        </table>
      </div>
    )}
  </>
}
