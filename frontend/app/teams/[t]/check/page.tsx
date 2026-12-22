"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useParams } from "next/navigation"
import { api, ApiError, day, isLocked, type Decision } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { useTeam } from "@/components/team"
import { LoadError } from "@/components/LoadError"

type Quote = { author: string; at: string; body: string }

/** B5 확인 필요 카드: AI가 확신하지 못한 결정을 한 장씩 본다(맞아요 · 결정 아님 · 고치기) */
export default function Check() {
  const { t } = useParams<{ t: string }>()
  const team = useTeam()
  const [list, setList] = useState<Decision[] | null>(null)
  const [i, setI] = useState(0)
  const [quotes, setQuotes] = useState<Quote[] | null>(null)
  const [evErr, setEvErr] = useState(false) // R168: 근거를 못 받은 것을 "근거 없음"과 구분
  const [edit, setEdit] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const [handled, setHandled] = useState(0)

  // 처음 연 때의 목록으로 넘긴다(처리한 카드가 빠져도 번호가 흔들리지 않게)
  useEffect(() => {
    api<Decision[]>(`/teams/${t}/decisions`).then(ds => setList(ds.filter(d => d.status === "NEEDS_CHECK"))).catch(x => setErr((x as Error).message))
  }, [t])
  const d = list?.[i]
  useEffect(() => {
    if (!d) { document.getElementById("card")?.focus(); return } // R146: 다 본 화면 제목으로도 옮긴다
    let live = true // 카드를 넘긴 뒤 늦게 온 앞 카드의 근거는 버린다
    api<Quote[]>(`/teams/${t}/decisions/${d.id}/evidence`).then(q => { if (live) { setQuotes([...q].reverse()); setEvErr(false) } }, () => { if (live) { setQuotes([]); setEvErr(true) } })
    document.getElementById("card")?.focus()
    return () => { live = false; setEvErr(false) } // R179: 다음 카드에 앞 카드의 실패 안내가 남지 않게
  }, [t, d])

  function next() { setI(n => n + 1); setQuotes(null); setEdit(null); setErr(null) }
  async function act(path: string, body?: unknown) {
    if (!d) return
    setBusy(true); setErr(null)
    try { await api(`/teams/${t}/decisions/${d.id}/${path}`, body ? { body } : { method: "POST" }); setHandled(n => n + 1); next() }
    catch (x) {
      // 다른 팀원이 먼저 뺐거나 지운 결정이면 다음 카드로
      if (x instanceof ApiError && x.status === 403) { setHandled(n => n + 1); next() } // 건너뛴 개수에 넣지 않는다
      else {
        setErr((x as Error).message)
        // 그사이 값이 바뀌었으면(409) 이 카드의 지금 값을 다시 받아 보여 준다(다시 '맞아요'는 새 값으로)
        if (x instanceof ApiError && x.status === 409) api<Decision[]>(`/teams/${t}/decisions`).then(ds => {
          const now = ds.find(y => y.id === d.id)
          if (now) setList(l => l && l.map(y => y.id === now.id ? now : y))
        }).catch(() => {})
      }
    } finally { setBusy(false) }
  }

  if (!list) return <main id="main" className="body">{err ? <LoadError msg={err} /> : <div className="skel" style={{ height: 160 }} />}</main>

  if (!d) {
    const skipped = list.length - handled
    return (
      <main id="main" className="body">
        <h1 className="mt" id="card" tabIndex={-1}>{list.length ? "확인할 결정을 다 봤어요" : "확인할 결정이 없어요"}</h1>
        {skipped > 0 && <p className="sub">건너뛴 {skipped}개는 아직 확인 전이에요</p>}
        <div className="foot"><Link className="btn primary block" href={`/teams/${t}`}>결정 장부 보기</Link></div>
      </main>
    )
  }

  const ro = isLocked(team)
  return (
    <main id="main" className="body">
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
        <Link className="back" href={`/teams/${t}`} aria-label={`확인 필요 ${i + 1} / ${list.length}, 결정 장부로`}><Icon n="back" /><span aria-hidden>확인 필요 {i + 1} / {list.length}</span></Link>
        <button className="btn ghost sm" onClick={next} disabled={busy}>건너뛰기</button>
      </div>
      <div id="card" tabIndex={-1} aria-label={`확인 필요 ${list.length}개 중 ${i + 1}번째`} role="group">
        <span className="tag guess mt">AI 추정</span>
        <div className="topic mt">{d.topic}</div>
        <h1 style={{ marginTop: 4, overflowWrap: "anywhere" }}>{d.value}</h1>
      </div>

      {evErr && <p className="err mt" role="alert">근거 대화를 불러오지 못했어요. 맞는지 확인하기 전에 다시 열어 주세요</p>}
      {quotes === null ? <div className="skel mt" style={{ height: 80 }} /> : quotes.length > 0 && <>
        <h2>근거</h2>
        <ul className="plain">{quotes.map((q, k) => <li key={k} className="mt">
          <div className="sub" style={{ margin: "0 0 4px" }}>
            {k > 0 && quotes[k - 1].at.slice(0, 10) === q.at.slice(0, 10) ? "같은 날" : day(q.at)} {q.at.slice(11, 16)}, {q.author}
          </div>
          <div className="quote" style={{ whiteSpace: "pre-wrap" }}>{q.body}</div>
        </li>)}</ul>
      </>}

      {edit !== null && <form className="mt" onKeyDown={e => { if (e.key === "Escape") e.currentTarget.querySelector<HTMLButtonElement>(".btn.ghost")?.click() }} onSubmit={e => { e.preventDefault(); act("confirm", { value: edit }) }}>
        <div className="field"><label htmlFor="fix">바른 값</label><input id="fix" className="input" value={edit} onChange={e => setEdit(e.target.value)} maxLength={200} autoFocus /></div>
        <div className="acts"><button className="btn primary sm" disabled={busy || !edit.trim()}>이 값으로 확인</button><button type="button" className="btn ghost sm" onClick={() => { setEdit(null); document.getElementById("card")?.focus() }}>취소</button></div>
      </form>}
      {err && <p className="err" role="alert">{err}</p>}

      {ro && <p className="sub mt">{team?.ended ? "끝난 팀이라 읽기만 할 수 있어요" : "삭제가 예약된 팀이라 읽기만 할 수 있어요"}</p>}
      {!ro && edit === null && <div className="foot col">
        <button className="btn primary" disabled={busy} onClick={() => act("confirm", { value: d.value, expected: d.value })}>맞아요</button>
        <div style={{ display: "flex", gap: "var(--s2)" }}>
          <button className="btn" disabled={busy} onClick={() => act("dismiss")}>결정이 아니에요</button>
          <button className="btn" disabled={busy} onClick={() => setEdit(d.value)}>고치기</button>
        </div>
      </div>}
    </main>
  )
}
