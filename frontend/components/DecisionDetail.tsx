"use client"
import { useCallback, useEffect, useRef, useState } from "react"
import { useRouter } from "next/navigation"
import { api, ApiError, arrowKeys, day, isEnded, type Decision, type Quote, type Todo, jo, useOnline } from "@/lib/api"
import { useTeam } from "@/components/team"
import { Icon } from "@/components/Icon"
import { useToast } from "@/components/useToast"
import { LoadError } from "@/components/LoadError"
import { Sheet } from "@/components/Sheet"

/** B8 결정 상세 + B9 결정 고치기 + 문제 신고 */
export function DecisionDetail({ t, d, embedded = false, onChange, startFix = false }: { t: string; d: string; embedded?: boolean; onChange?: () => void; startFix?: boolean }) {
  const W = embedded ? "section" : "main" // 넓은 화면 장부 오른쪽 칸에서는 뒤로 가기 없이
  const router = useRouter()
  const team = useTeam()
  const { toast, view } = useToast()
  const [dec, setDec] = useState<Decision | null>(null)
  const [missing, setMissing] = useState(false)
  const [edit, setEdit] = useState<string | null>(null)
  const [mode, setMode] = useState<"fix" | "not" | "open">("fix") // B9: 내용 고치기 / 결정이 아니에요 / 아직 안 정했어요
  const [report, setReport] = useState(false)
  const [todos, setTodos] = useState<Todo[]>([])
  const [quotes, setQuotes] = useState<Quote[]>([])
  const [evOk, setEvOk] = useState(false)
  const [evBad, setEvBad] = useState(false) // 근거를 못 받은 것과 근거가 가려진 것을 구분
  const [evTry, setEvTry] = useState(0)
  useEffect(() => { setEvOk(false); api<Quote[]>(`/teams/${t}/decisions/${d}/evidence`).then(q => { setQuotes(q); setEvBad(false); setEvOk(true) }).catch(() => setEvBad(true)) }, [t, d, evTry]) // eslint-disable-line react-hooks/set-state-in-effect
  useEffect(() => { api<Todo[]>(`/teams/${t}/board?mine=false`).then(xs => setTodos(xs.filter(x => String(x.decisionId) === d))).catch(() => {}) }, [t, d])
  const [kind, setKind] = useState<"WRONG" | "PRIVACY">("WRONG")
  const [note, setNote] = useState("")
  const [err, setErr] = useState<string | null>(null)

  const fixOnce = useRef(startFix) // R81: '아니에요'로 들어오면 고치기 시트를 바로 연다(한 번만)
  const load = useCallback(() => api<Decision[]>(`/teams/${t}/decisions`).then(all => {
    const x = all.find(y => String(y.id) === d); if (x) setDec(x); else setMissing(true)
    if (x && fixOnce.current) { fixOnce.current = false; if (x.status !== "CONFIRMED") setEdit(x.value) } // 이미 확인된 결정은 그대로 보여 준다
  }).catch(e => setErr(e.message)), [t, d])
  const [sheetErr, setSheetErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => { load() }, [load])
  const online = useOnline()
  const canConfirm = team != null && !team.ended && !team.deletionAt && online // 승인된 팀원 누구나 확인할 수 있다(백엔드와 같게), 끝난 팀·끊겼을 때는 읽기만

  const [acting, setActing] = useState(false) // 확인·풀기·고치기 연타 막기
  async function confirm(value: string) {
    if (acting) return
    setErr(null); setActing(true)
    try { await api(`/teams/${t}/decisions/${d}/confirm`, { body: { value, expected: dec?.value } }); setEdit(null); toast("확인한 결정으로 바꿨어요"); load(); onChange?.() } catch (x) { setErr((x as Error).message); if ([409, 403].includes((x as { status?: number }).status ?? 0)) { load(); onChange?.(); setEdit(null) } /* R165: 새 값을 보이게 시트를 닫는다 */ } finally { setActing(false) } // R91: 본 값과 지금 값이 다르면 서버가 409, 새 값을 다시 보여 준다
  }
  async function reopen() {
    if (acting) return
    setErr(null); setActing(true)
    try { await api(`/teams/${t}/decisions/${d}/reopen`, { body: { expected: dec?.value } }); setEdit(null); toast("아직 안 정한 결정으로 돌렸어요"); load(); onChange?.() } catch (x) { setErr((x as Error).message); if (x instanceof ApiError && (x.status === 409 || x.status === 403)) { load(); onChange?.() } /* R184: 다른 사람이 먼저 바꾸거나 뺐으면 목록도 다시 */ /* R165 */ } finally { setActing(false) }
  }
  async function notDecision() {
    if (acting) return
    setErr(null); setActing(true)
    try {
      await api(`/teams/${t}/decisions/${d}/dismiss`, { body: { expected: dec?.value } }); setEdit(null); toast("장부에서 뺐어요"); onChange?.()
      if (embedded) load(); else router.replace(`/teams/${t}`)
    } catch (x) { setErr((x as Error).message); if (x instanceof ApiError && (x.status === 409 || x.status === 403)) { load(); onChange?.() } /* R184: 다른 사람이 먼저 바꾸거나 뺐으면 목록도 다시 */ } finally { setActing(false) }
  }
  async function unconfirm() {
    if (acting || !window.confirm("확인을 풀까요?\n\n다음 정리부터 AI가 값을 바꿀 수 있고, 팀에 알림이 가요")) return // R165
    setErr(null); setActing(true)
    try { await api(`/teams/${t}/decisions/${d}/unconfirm`, { body: { expected: dec?.value } }); toast("확인을 풀었어요"); load(); onChange?.() } catch (x) { setErr((x as Error).message); if (x instanceof ApiError && (x.status === 409 || x.status === 403)) { load(); onChange?.() } /* R184: 다른 사람이 먼저 바꾸거나 뺐으면 목록도 다시 */ } finally { setActing(false) }
  }
  async function sendReport(e: React.FormEvent) {
    e.preventDefault(); if (busy) return
    setBusy(true); setSheetErr(null)
    try { await api(`/teams/${t}/decisions/${d}/reports`, { body: { kind, note } }); setReport(false); setNote(""); toast(team?.role === "ORGANIZER" ? "신고했어요. 팀 탭의 들어온 신고에서 볼 수 있어요" : "신고했어요. 정리 담당이 확인해요") }
    catch (x) { setSheetErr((x as Error).message) } finally { setBusy(false) }
  }

  if (missing) return <W id={embedded ? undefined : "main"} className={embedded ? undefined : "body"}>{!embedded && <button className="back" onClick={() => router.back()}><Icon n="back" />결정 장부</button>}<div className="empty"><p>없는 결정이에요</p></div></W>
  if (!dec) return <W id={embedded ? undefined : "main"} className={embedded ? undefined : "body"}>{!embedded && <h1 className="sr-only">결정</h1>}{err ? <LoadError msg={err} retry={() => { setErr(null); load() }} /> : <><div className="skel" aria-busy="true" /><div className="skel" /></>}</W>
  const hist = [...dec.history].reverse()
  const at = [...(dec.historyAt ?? [])].reverse()
  const by = [...(dec.historyBy ?? [])].reverse()

  return (
    <W id={embedded ? undefined : "main"} className={embedded ? undefined : "body"}>
      {!embedded && <button className="back" onClick={() => router.push(`/teams/${t}`)}><Icon n="back" />결정 장부</button>}
      <div className="topic mt"><span>{dec.topic}</span>{dec.status === "CONFIRMED" && <span className="tag ok"><Icon n="check" />{dec.confirmedBy ? `${dec.confirmedBy} 확인` : "확인됨"}</span>}</div>
      {/* 장부 옆 패널이면 페이지 제목(h1)이 따로 있으니 h2 */}
      {embedded ? <h2 className="h1" style={{ marginTop: 4, overflowWrap: "anywhere" }}>{dec.value}</h2> : <h1 style={{ marginTop: 4, overflowWrap: "anywhere" }}>{dec.value}</h1>}

      {dec.proposed && (
        <div className="warn mt">
          <div className="topic">대화에서 새로 나온 값</div>
          <p style={{ marginTop: 4 }}><b>{dec.proposed}</b></p>
          {canConfirm && <div className="acts"><button className="btn sm" disabled={acting} onClick={() => confirm(dec.proposed!)}>이 값으로 확인</button><button className="btn ghost sm" disabled={acting} onClick={() => confirm(dec.value)}>지금 값 그대로</button></div>}
        </div>
      )}

      {hist.length > 1 && <>
        <h2>바뀐 과정</h2>
        <div className="tl">
          {hist.map((h, i) => <div key={i} className={`step${i === 0 ? " cur" : ""}`}>
            {at[i] && <div className="sub" style={{ margin: "0 0 4px" }}>{day(at[i]!)} {at[i]!.slice(11, 16)}{by[i] && `, ${by[i]}`}</div>}
            <div className="quote" style={i ? { color: "var(--ink-2)" } : undefined}>{h}{i > 0 && <span className="tag" style={{ marginLeft: 6 }}>이전</span>}</div></div>)}
        </div>
      </>}

      {evBad && <LoadError what="근거 대화를" retry={() => setEvTry(n => n + 1)} />}
      {evOk && quotes.length === 0 && <p className="sub mt">남아 있는 근거 대화가 없어요. 보관 기간이 지나 지웠거나 말한 팀원이 나갔어요</p>}
      {quotes.length > 0 && <>
        <h2>근거 대화</h2>
        <ul className="plain">{quotes.map((q, i) => <li key={i} className="mt">
          <div className="sub" style={{ margin: "0 0 4px" }}>{day(q.at)} {q.at.slice(11, 16)}, {q.author}{q.recordedBy && q.recordedBy !== q.author && ` (${q.recordedBy}${jo(q.recordedBy, "이", "가")} 붙여 넣었어요)`}</div>
          <div className="quote" style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{q.body}</div>
        </li>)}</ul>
      </>}

      {todos.length > 0 && <>
        <h2>걸린 할 일</h2>
        <div className="list">
          {todos.map(x => <div key={x.id} className="row">
            <div className="topic"><span style={x.done ? { textDecoration: "line-through" } : undefined}>{x.task}</span>{x.done && <span className="tag">끝남</span>}{x.recheck && <span className="tag guess">다시 확인</span>}</div>
            <div className="sub">{x.ownerLeft ? "나간 팀원" : x.ownerName ?? "담당자 없음"}{x.due && `, ${day(x.due)}까지`}</div>
          </div>)}
        </div>
      </>}

      {edit !== null && (
        <Sheet label="ed" busy={acting} onClose={() => setEdit(null)}>
          <form onSubmit={e => { e.preventDefault(); if (mode === "fix") confirm(edit); else if (mode === "open") reopen(); else notDecision() }}>
            <h2 id="ed" style={{ marginTop: 0 }}>결정 고치기</h2>
            <div className="chips" style={{ flexWrap: "wrap", overflow: "visible" }} role="radiogroup" aria-label="어떻게 고칠까요" onKeyDown={arrowKeys}>
              {([["fix", "내용 고치기"], ["not", "결정이 아니에요"], ["open", "아직 안 정했어요"]] as const).filter(([k]) => k !== "open" || dec.status !== "NEEDS_CHECK").map(([k, l]) => // R107: 이미 확인 필요면 되돌릴 게 없다
                <button type="button" key={k} role="radio" aria-checked={mode === k} tabIndex={mode === k ? 0 : -1} className={`chip${mode === k ? " on" : ""}`} onClick={() => { setMode(k); setErr(null); if (k === "fix") requestAnimationFrame(() => document.getElementById("v")?.focus()) }}>{l}</button>)}
            </div>
            {mode === "fix" && <div className="field"><label htmlFor="v">{dec.topic}</label><input id="v" className="input" data-autofocus="" maxLength={200} value={edit} onChange={e => setEdit(e.target.value)} />
              <p className="help">지금 내용은 &lsquo;이전&rsquo;으로 남고 고친 사람 이름이 붙어요</p></div>}
            {mode === "not" && <p className="help mt">{dec.status === "CONFIRMED" ? "확인된 결정은 먼저 '아직 안 정했어요'로 돌린 뒤 뺄 수 있어요" : "장부에서 빠지고, 걸린 할 일은 결정 없이 남아요"}</p>}
            {mode === "open" && <p className="help mt">확인 필요로 돌아가 팀원이 다시 확인해요</p>}
            {err && <p className="err" role="alert">{err}</p>}
            <div className="acts mt2"><button type="button" className="btn" disabled={acting} onClick={() => setEdit(null)}>취소</button>
              <button className="btn primary" style={{ flex: 1 }} disabled={acting || (mode === "fix" && !edit.trim()) || (mode === "not" && dec.status === "CONFIRMED")}>{acting ? "저장하는 중" : mode === "not" ? "장부에서 빼기" : mode === "open" ? "확인 필요로 돌리기" : "저장"}</button></div>
          </form>
        </Sheet>
      )}
      {err && edit === null && <p className="err" role="alert">{err}</p>}

      <button className="btn sm mt2" onClick={() => { setSheetErr(null); setReport(true) }}>잘못 뽑혔거나 개인정보가 보이면 신고</button>

      {!canConfirm && team != null && <p className="sub mt">{!online ? "연결이 끊겨 읽기만 할 수 있어요" : team.deletionAt && !isEnded(team) ? "삭제가 예약된 팀이라 읽기만 할 수 있어요" : "끝난 팀이라 읽기만 할 수 있어요"}</p>}
      {canConfirm && (
        <div className="foot">
          <button className="btn" onClick={() => { setMode("fix"); setErr(null); setEdit(dec.value) }}><Icon n="edit" />고치기</button>
          {dec.status === "CONFIRMED" ? <button className="btn" disabled={acting} onClick={unconfirm}>확인 풀기</button> : <button className="btn primary" disabled={acting} onClick={() => confirm(dec.value)}>맞아요</button>}
        </div>
      )}

      {report && (
        <Sheet label="rp" busy={busy} onClose={() => setReport(false)}>
          <form onSubmit={sendReport}>
            <h2 id="rp" style={{ marginTop: 0 }}>무엇이 문제인가요?</h2>
            <div className="mt" role="radiogroup" aria-label="문제 종류" onKeyDown={arrowKeys}>
              {([["WRONG", "잘못 정리됐어요"], ["PRIVACY", "개인정보가 보여요"]] as const).map(([k, l]) =>
                <button type="button" key={k} role="radio" aria-checked={kind === k} tabIndex={kind === k ? 0 : -1} data-autofocus={kind === k ? "" : undefined} className={`opt${kind === k ? " on" : ""}`} onClick={() => setKind(k)}><span className="radio" />{l}</button>)}
            </div>
            <div className="field"><label htmlFor="nt">메모 (선택)</label><textarea id="nt" className="input" style={{ minHeight: 96 }} maxLength={500} value={note} onChange={e => setNote(e.target.value)} /></div>
            {sheetErr && <p className="err" role="alert">{sheetErr}</p>}
            <div className="acts"><button className="btn primary" style={{ flex: 1 }} disabled={busy}>신고하기</button><button type="button" className="btn" disabled={busy} onClick={() => setReport(false)}>취소</button></div>
          </form>
        </Sheet>
      )}
      {view}
    </W>
  )
}
