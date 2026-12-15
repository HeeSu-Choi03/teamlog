"use client"
import { useState } from "react"
import { addDays, api, day, kstToday, type Decision, type Member, type Todo } from "@/lib/api"

type Filter = "open" | "recheck" | "none" | "done"
const daysBetween = (a: string, b: string) => Math.round((Date.parse(b) - Date.parse(a)) / 86400000)

/** W4 넓은 화면 팀 전체 할 일 표: 거르기, 담당·마감 정렬, 정리 담당은 여러 개 골라 담당·마감 한 번에 바꾸기 */
export function TodoTable({ t, items, members, ds, me, org, ro, act }: {
  t: string; items: Todo[]; members: Member[]; ds: Decision[]; me?: number; org: boolean; ro: boolean
  act: (fn: () => Promise<unknown>) => Promise<boolean>
}) {
  const [f, setF] = useState<Filter>("open")
  const [sort, setSort] = useState<{ k: "owner" | "due"; up: boolean }>({ k: "due", up: true })
  const [sel, setSel] = useState<Set<number>>(new Set())
  const [due, setDue] = useState("")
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

  async function bulk(path: (x: Todo) => string, body: object) {
    // ponytail: 하나씩 보낸다. 묶음 API는 한 번에 수십 개를 바꾸게 되면
    for (const x of picked) if (!(await act(() => api(path(x), { method: "PUT", body })))) return
    setSel(new Set())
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
    <div className="chips mt">{chip("open", "진행 중")}{chip("recheck", "다시 확인")}{chip("none", "담당자 없음")}{chip("done", "끝난 것")}</div>
    {org && !ro && picked.length > 0 && (
      <div className="bulk mt" role="toolbar" aria-label={`${picked.length}개 고름`}>
        <span>{picked.length}개 고름</span>
        <select className="input" aria-label="고른 일의 담당자 바꾸기" value="" onChange={e => e.target.value && bulk(x => `/teams/${t}/todos/${x.id}/owner`, { memberId: e.target.value === "none" ? null : Number(e.target.value) })}>
          <option value="">담당자 바꾸기</option>
          <option value="none">담당자 없음</option>
          {members.map(m => <option key={m.id} value={m.id}>{m.chatName ?? m.writtenName}</option>)}
        </select>
        <input type="date" className="input" aria-label="고른 일의 새 마감일" value={due} min={addDays(today, -365)} max={addDays(today, 365 * 5)} onChange={e => setDue(e.target.value)} />
        <button className="btn sm" disabled={!due} onClick={() => bulk(x => `/teams/${t}/todos/${x.id}/due`, { due }).then(() => setDue(""))}>마감 바꾸기</button>
        <button className="btn ghost sm" onClick={() => setSel(new Set())}>고르기 풀기</button>
      </div>
    )}
    {rows.length === 0 ? <div className="empty"><p>해당하는 할 일이 없어요</p></div> : (
      <div className="list mt" style={{ overflowX: "auto" }}>
        <table className="tbl">
          <thead><tr>
            {org && !ro && <th style={{ width: 52 }}><input type="checkbox" aria-label="모두 고르기" checked={all} onChange={() => setSel(all ? new Set() : new Set(rows.map(x => x.id)))} /></th>}
            <th>할 일</th>{head("owner", "담당")}{head("due", "마감")}<th>걸린 결정</th><th>상태</th>
          </tr></thead>
          <tbody>{rows.map(x => {
            const own = x.ownerId != null && x.ownerId === me
            const late = !x.done && x.due && x.due < today ? daysBetween(x.due, today) : 0
            const d = ds.find(y => y.id === x.decisionId)
            return (
              <tr key={x.id} className={sel.has(x.id) ? "on" : undefined}>
                {org && !ro && <td><input type="checkbox" aria-label={`${x.task} 고르기`} checked={sel.has(x.id)} onChange={() => toggle(x.id)} /></td>}
                <td className={x.done ? "done-t" : undefined} style={{ overflowWrap: "anywhere" }}>{x.task}</td>
                <td className={name(x) ? undefined : "sub"}>{name(x) || "담당자 없음"}</td>
                <td>{x.due ? day(x.due) : <span className="sub">날짜 없음</span>}</td>
                <td className="sub">{d?.topic ?? ""}</td>
                <td>
                  {late > 0 && <span style={{ color: "var(--bad)" }}>{late}일 지남</span>}
                  {x.recheck && !x.done && <span className="tag warn">다시 확인</span>}
                  {own && !ro && <button className="btn ghost sm" aria-pressed={x.done} onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/done`, { method: "PUT", body: { done: !x.done } }))}>{x.done ? "끝냄 풀기" : "끝냄"}</button>}
                  {!own && x.done && <span className="sub">끝남</span>}
                </td>
              </tr>
            )
          })}</tbody>
        </table>
      </div>
    )}
  </>
}
