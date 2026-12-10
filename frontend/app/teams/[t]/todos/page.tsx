"use client"
import { useCallback, useEffect, useState } from "react"
import { useParams } from "next/navigation"
import { api, day, type Todo } from "@/lib/api"
import { useTeam } from "@/components/team"
import { Icon } from "@/components/Icon"

/** B12 내 할 일 + B17 약속 보드 */
export default function Todos() {
  const { t } = useParams<{ t: string }>()
  const team = useTeam()
  const [mine, setMine] = useState(false)
  const [items, setItems] = useState<Todo[] | null>(null)
  const [err, setErr] = useState<string | null>(null)

  const load = useCallback(() => api<Todo[]>(`/teams/${t}/board?mine=${mine}`).then(setItems).catch(e => setErr(e.message)), [t, mine])
  useEffect(() => { load() }, [load])

  async function act(fn: () => Promise<unknown>) { setErr(null); try { await fn(); await load() } catch (x) { setErr((x as Error).message) } }
  const me = team?.memberId
  const open = (items ?? []).filter(x => !x.done), done = (items ?? []).filter(x => x.done)

  const row = (x: Todo) => {
    const own = x.ownerId != null && x.ownerId === me
    return (
      <div key={x.id} className="todo">
        <button className={`box${x.done ? " on" : ""}`} role="checkbox" aria-checked={x.done} aria-label={`${x.task} 끝냄`} disabled={!own}
          onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/done`, { method: "PUT", body: { done: !x.done } }))}>
          <span>{x.done && <Icon n="check" />}</span>
        </button>
        <div style={{ flex: 1, minWidth: 0 }}>
          <div className={x.done ? "done-t" : undefined} style={{ fontSize: 16, lineHeight: 1.5, overflowWrap: "anywhere" }}>{x.task}</div>
          <div className="due">{x.ownerLeft ? "나간 팀원" : x.ownerName ?? "담당자 없음"}{x.due && `, ${day(x.due)}까지`}{x.recheck && <span className="tag guess" style={{ marginLeft: 6 }}>결정이 바뀜</span>}</div>
          {x.ownerId == null && !x.done && <button className="btn sm mt" onClick={() => act(() => api(`/teams/${t}/todos/${x.id}/claim`, { method: "POST" }))}>내가 할게요</button>}
        </div>
      </div>
    )
  }

  return (
    <main className="body">
      <h1 className="mt">할 일</h1>
      <div className="seg" role="tablist">
        <button role="tab" aria-selected={!mine} className={!mine ? "on" : ""} onClick={() => setMine(false)}>팀 전체</button>
        <button role="tab" aria-selected={mine} className={mine ? "on" : ""} onClick={() => setMine(true)}>내 할 일</button>
      </div>
      {err && <p className="err" role="alert">{err}</p>}
      {items === null && !err && <><div className="skel" /><div className="skel" /></>}
      {items && items.length === 0 && <div className="empty"><p>{mine ? "맡은 할 일이 없어요" : "아직 할 일이 없어요"}</p></div>}
      {open.length > 0 && <div className="list mt">{open.map(row)}</div>}
      {done.length > 0 && <><h2>끝낸 일 {done.length}</h2><div className="list">{done.map(row)}</div></>}
    </main>
  )
}
