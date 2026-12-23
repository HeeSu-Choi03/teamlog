"use client"
import { useEffect, useRef, useState } from "react"
import Link from "next/link"
import { useParams } from "next/navigation"
import { readText, transcriptText } from "@/lib/transcript"
import { api, ApiError, arrowKeys, day, jo, useMedia, isEnded, isLocked, UPLOAD_CONSENT, type IngestResult, type Member, type Plan } from "@/lib/api"
import { Check } from "@/components/Check"
import { useTeam, useUploadsFrom } from "@/components/team"

type Source = { id: number; kind: string; uploader: string | null; coveredUntil: string | null; uploadedAt: string; messages: number }
const KIND: Record<string, string> = { KAKAO_FILE: "카톡 파일", PASTE: "붙여넣기", MEETING: "회의 기록", SLACK: "슬랙", DISCORD: "디스코드", NOTE: "메시지 하나" }
import { Icon } from "@/components/Icon"
import { Sheet } from "@/components/Sheet"
import { useToast } from "@/components/useToast"
import type { Decision } from "@/lib/api"

// 올리기가 멈춘 이유(B3·B3c·B3d·B3e): 서버 UploadStop의 code와 값
type Stop = { code: string; from?: string; to?: string; authors?: number; overlap?: number; team?: string; until?: string }
const B3: Record<string, [string, string]> = {
  NOT_KAKAO: ["카톡 대화 파일이 아닌 것 같아요", "카톡 대화 내보내기 파일(.txt)만 읽어요"],
  EMPTY: ["빈 파일이에요", "파일에 대화가 없어요. 다시 내보내 주세요"],
  ENGLISH: ["영어로 설정된 카톡에서 내보낸 파일이에요", "카톡 언어를 한국어로 바꾼 뒤 다시 내보내 주세요"],
  TOO_LARGE: ["파일이 너무 커요", "10MB까지 올릴 수 있어요"],
}
/** "2026-12-09T21:40" → "12월 9일(수) 21:40" (서버가 주는 한국 시각 그대로) */
const at = (s: string) => {
  const [y, m, d] = s.slice(0, 10).split("-").map(Number)
  return `${m}월 ${d}일(${"일월화수목금토"[new Date(Date.UTC(y, m - 1, d)).getUTCDay()]}) ${s.slice(11, 16)}`
}

// B2 정리 작업(서버 SummarizeJobs): step 1 읽기 · 2 참여자 · 3 결정과 할 일 · 4 이어 붙이기
type Job = { id: number; status: "RUNNING" | "DONE" | "FAILED"; step: number; total: number; done: number; authors: number; firstAt: string | null; lastAt: string | null; startedAt?: string; todoFrom?: number; first?: boolean }
const md = (s: string) => `${Number(s.slice(5, 7))}월 ${Number(s.slice(8, 10))}일`

const today = () => new Date(Date.now() + 9 * 3600e3).toISOString().slice(0, 10)
const hourAgo = () => new Date(Date.now() + 8 * 3600e3).toISOString().slice(0, 16) // KST 기준 한 시간 전

/** B1 대화 올리기(카톡 파일·붙여넣기) + C2 회의 기록 올리기 + B2 정리 */
export default function Records() {
  const team = useTeam()
  const { t } = useParams<{ t: string }>()
  const [mode, setMode] = useState<"file" | "paste" | "meeting">("file")
  const [guide, setGuide] = useState(false) // C3 쓰는 앱에서 받아쓰기 꺼내기
  const [text, setText] = useState(""); const [fileName, setFileName] = useState("")
  const [date, setDate] = useState(today())
  const [start, setStart] = useState(hourAgo()); const [att, setAtt] = useState<string[]>([]); const [ext, setExt] = useState("")
  // C2: 참석자는 팀원 칩으로 고른다(이름을 손으로 맞춰 쓰다 틀리면 화자를 못 잇는다)
  const [names, setNames] = useState<string[] | null>(null)
  const [namesErr, setNamesErr] = useState(false) // R102: 못 받은 것을 "이어진 팀원 없음"으로 보이지 않게
  useEffect(() => { if (!namesErr) api<Member[]>(`/teams/${t}/members`).then(ms => setNames(ms.flatMap(m => m.chatName ? [m.chatName] : []))).catch(() => setNamesErr(true)) }, [t, namesErr])
  // A7 빈 팀 홈의 '회의 기록 올리기'에서 오면 회의 기록으로
  // R99: 칸 밖에 파일을 놓아도 브라우저가 그 파일을 열어 적던 것을 날리지 않게
  useEffect(() => { const stop = (e: DragEvent) => { if (e.dataTransfer?.types.includes("Files")) e.preventDefault() }; window.addEventListener("dragover", stop); window.addEventListener("drop", stop); return () => { window.removeEventListener("dragover", stop); window.removeEventListener("drop", stop) } }, [])
  useEffect(() => { if (new URLSearchParams(window.location.search).get("m") === "meeting") Promise.resolve().then(() => setMode("meeting")) }, [])
  const [busy, setBusy] = useState(false)
  const [over, setOver] = useState(false) // W5 파일을 끌어 올리는 중
  const wide = useMedia("(min-width:1024px)")
  const [stop, setStop] = useState<Stop | null>(null)
  const [okd, setOkd] = useState("") // 이미 확인한 것(&gap=true, &other=true): 다음 멈춤에서도 유지
  const [howto, setHowto] = useState(false)
  // 멈춤 화면이 뜨면 제목으로 포커스를 옮겨 화면 읽기 프로그램이 바뀐 것을 읽게 한다
  const [result, setResult] = useState<string | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [plan, setPlan] = useState<Plan | null>(null)
  // 올리기마다 받는 두 가지 동의(기획안 R11), 단톡 대화는 정리 담당이 단톡방에 알린 지 6시간 뒤부터
  const [told, setTold] = useState(false); const [abroad, setAbroad] = useState(false)
  const up = useUploadsFrom(t)
  const from = up.from
  const chat = mode !== "meeting"
  const wait = chat && (up.waiting || up.failed)

  useEffect(() => { api<Plan>(`/teams/${t}/plan`).then(setPlan).catch(() => {}) }, [t, result])
  // C1 올린 기록: 올리거나 정리할 때마다 다시 불러온다
  const [sources, setSources] = useState<Source[] | null>(null)
  const [srcErr, setSrcErr] = useState(false)
  const [srcTry, setSrcTry] = useState(0)
  useEffect(() => { api<Source[]>(`/teams/${t}/sources`).then(x => { setSources(x); setSrcErr(false) }).catch(() => setSrcErr(true)) }, [t, result, srcTry])

  async function pick(f: File | undefined) {
    if (!f) return
    setFileName(f.name); setErr(null); setOkd(""); setText("") // R181: 앞 파일 내용이 새 파일 이름으로 올라가지 않게
    if (!/\.txt$/i.test(f.name)) { setStop({ code: "NOT_KAKAO" }); return }
    if (f.size > 10 * 1024 * 1024) { setStop({ code: "TOO_LARGE" }); return }
    if (f.size === 0) { setStop({ code: "EMPTY" }); return }
    try { setText(await readText(f)) } catch { setErr("파일을 읽지 못했어요. 다시 골라 주세요") }
  }
  const split = (s: string) => s.split(/[,\n]/).map(x => x.trim()).filter(Boolean)

  // 다른 파일 고르기·다시 내보내기·확인: 처음 화면으로
  function reset() { setStop(null); setText(""); setFileName(""); setOkd(""); setHowto(false) }
  async function upload(e?: React.FormEvent, also = "") {
    e?.preventDefault()
    if (mode === "meeting" && !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(start)) { setErr("회의를 시작한 때를 골라 주세요"); return } // R170
    setBusy(true); setErr(null); setResult(null)
    const ok = okd + also; setOkd(ok)
    try {
      const q = `?consent=${UPLOAD_CONSENT}`
      const r = mode === "file" ? await api<IngestResult>(`/teams/${t}/uploads/kakao${q}${ok}`, { text })
        : mode === "paste" ? await api<IngestResult>(`/teams/${t}/uploads/paste${q}`, { body: { text, date } })
        : await api<IngestResult>(`/teams/${t}/uploads/meeting${q}`, { body: { text, startedAt: `${start.slice(0, 16)}:00`, attendees: att, externals: split(ext) } })
      setJob(j => j?.status === "DONE" ? null : j) // 옛 정리 결과가 새 업로드에 붙지 않게
      setResult(`새 메시지 ${r.added}개를 넣었어요` + (r.duplicate ? `, 이미 있던 ${r.duplicate}개는 건너뛰었어요` : "") + (r.excluded ? `, 빼기를 요청한 ${r.excluded}개는 넣지 않았어요` : "") + (r.skippedLines ? `, 읽지 못한 줄 ${r.skippedLines}개는 빠졌어요` : "")) // R181
      setText(""); setFileName(""); setOkd(""); setStop(null); setTold(false); setAbroad(false) // 동의는 올리기마다
    } catch (x) {
      if (x instanceof ApiError && x.status === 422 && x.data?.code) setStop(x.data as Stop)
      else { setStop(null); setErr((x as Error).message) }
    } finally { setBusy(false) }
  }
  // 정리는 서버에서 계속 돈다: 시작하고 진행을 2초마다 물어본다. watch면 진행 화면(B2)·실패 화면(B3b)을 크게 보인다
  const [job, setJob] = useState<Job | null>(null)
  const [watch, setWatch] = useState(false)
  // 팀이 바뀌면 그 팀의 작업만(다른 팀 진행이 남지 않게)
  useEffect(() => { api<Job | Record<string, never>>(`/teams/${t}/summarize`).then(j => { setWatch(false); setJob("id" in j && j.status !== "DONE" ? j as Job : null) }).catch(() => setErr("정리 상태를 불러오지 못했어요. 정리가 이미 돌고 있을 수 있으니 잠시 뒤 다시 열어 주세요")) }, [t]) // R168
  useEffect(() => {
    if (job?.status !== "RUNNING") return
    let live = true // 멈춘 뒤(끝남·닫음) 늦게 온 응답은 버린다
    let id: ReturnType<typeof setTimeout>
    // 앞 요청이 끝난 뒤 2초 있다 다시 묻는다(느린 연결에서 요청이 쌓이거나 옛 진행률이 덮지 않게)
    let slow = false // R142: 서버·연결 오류 뒤와 숨은 탭에서는 천천히 묻는다
    let waiting = false
    const run = () => { waiting = false; api<Job>(`/teams/${t}/summarize`).then(j => { slow = false; if (live) got(j) }).catch(x => {
      slow = true
      // 권한이 없어졌거나(내보내짐 등) 요청이 잘못되면 더 묻지 않는다. 서버·연결 오류는 다음 차례에 다시
      if (live && x instanceof ApiError && x.status < 500) { setJob(null); setWatch(false); setErr(x.message) }
    }).finally(() => { if (live) tick() }) }
    const tick = () => { waiting = true; id = setTimeout(run, slow || document.visibilityState === "hidden" ? 10000 : 2000) }
    // R147: 탭으로 돌아오면 기다리지 않고 바로 묻는다
    const vis = () => { if (document.visibilityState === "visible" && waiting) { clearTimeout(id); run() } }
    document.addEventListener("visibilitychange", vis)
    tick()
    return () => { live = false; clearTimeout(id); document.removeEventListener("visibilitychange", vis) }
  }, [t, job?.status])
  function got(j: Job) {
    setJob(j)
    // 보고 있던 정리가 끝나면 결과 화면(B4), 정리할 게 없었으면 한 줄
    if (j.status === "DONE" && !j.total) { setWatch(false); setResult("새로 정리할 대화가 없어요") }
    else if (j.status === "DONE") setResult("정리가 끝났어요")
  }
  useEffect(() => { if (stop || watch) document.getElementById("stop")?.focus() }, [stop, watch, job?.status])
  async function summarize() {
    setBusy(true); setErr(null); setResult(null)
    try { setJob(null); setWatch(true); got(await api<Job>(`/teams/${t}/summarize`, { method: "POST" })) } // 바로 끝났으면(정리할 것 없음) 완료 안내
    catch (x) { setWatch(false); setErr((x as Error).message) } finally { setBusy(false) }
  }

  if (job && watch && job.status === "DONE") return <Result t={t} job={job} onClose={() => { setWatch(false); setResult(null) }} />
  if (job && watch && job.status !== "DONE") {
    if (job.status === "FAILED") return (
      <main id="main" className="body">
        <h1 className="mt" id="stop" tabIndex={-1}>정리를 끝내지 못했어요</h1>
        <p className="sub">메시지 {job.total.toLocaleString()}개 중 {job.done.toLocaleString()}개까지 읽었어요</p>
        <p className="mt">다시 시도하면 못 끝낸 부분만 다시 정리해요</p>
        {err && <p className="err" role="alert">{err}</p>}
        <div className="foot">
          <button className="btn" onClick={() => { setWatch(false); setJob(null) }}>나중에</button>
          <button className="btn primary" onClick={summarize} disabled={busy}>다시 시도</button>
        </div>
      </main>
    )
    const range = job.firstAt && job.lastAt ? ` (${md(job.firstAt)} ~ ${md(job.lastAt)})` : ""
    const steps = [`메시지 읽기${range}`, job.step < 2 ? "참여자 찾기" : `참여자 ${job.authors}명 찾기`, job.step === 3 && job.total ? `결정과 할 일 찾는 중 (${job.done.toLocaleString()}/${job.total.toLocaleString()})` : "결정과 할 일 찾기", "바뀐 결정 이어 붙이기"]
    return (
      <main id="main" className="body">
        <h1 className="mt" id="stop" tabIndex={-1}>대화를 정리하고 있어요</h1>
        <p className="sub">{job.total ? `메시지 ${job.total.toLocaleString()}개, ` : ""}화면을 떠나도 계속 정리해요</p>
        <p className="sr-only" aria-live="polite">{["메시지 읽는 중", "참여자 찾는 중", "결정과 할 일 찾는 중", "바뀐 결정 이어 붙이는 중"][job.step - 1] ?? ""}</p>
        <ol className="prog">
          {steps.map((s, i) => {
            const st = i + 1 < job.step ? "done" : i + 1 === job.step ? "now" : ""
            return <li key={i} className={st}>{st === "done" ? <Icon n="check" /> : <span className="dot" aria-hidden />}<span>{s}{st === "done" && <span className="sr-only"> 끝남</span>}</span></li>
          })}
        </ol>
        <div className="foot"><button className="btn" onClick={() => setWatch(false)}>닫고 기다리기</button></div>
      </main>
    )
  }

  if (stop) {
    const [title, why] = B3[stop.code] ?? []
    return (
      <main id="main" className="body">
        {title ? <>
          <h1 className="mt" id="stop" tabIndex={-1}>{title}</h1>
          {fileName && <p className="sub">올린 파일: {fileName}</p>}
          <div className="list mt"><div className="row">{why}</div></div>
          {howto && <ol className="steps mt">
            <li>단톡방 오른쪽 위 메뉴(≡)를 눌러요</li><li>아래 톱니바퀴(설정)를 눌러요</li>
            <li>대화 내용 내보내기에서 텍스트만 보내기를 골라요</li><li>받은 .txt 파일을 여기에 올려요</li>
          </ol>}
          <div className="foot col">
            <button className="btn primary" onClick={reset}>다른 파일 고르기</button>
            <div style={{ display: "flex", gap: "var(--s2)" }}>
              <button className="btn" onClick={() => setHowto(v => !v)} aria-expanded={howto}>내보내기 방법</button>
              <button className="btn" onClick={() => { reset(); setMode("meeting"); setTold(false); setAbroad(false) }}>회의 기록으로 올리기</button>
            </div>
          </div>
        </> : stop.code === "GAP" ? <>
          <h1 className="mt" id="stop" tabIndex={-1}>지난번 대화와 이어지지 않아요</h1>
          <p className="sub">{at(stop.from!)} ~ {at(stop.to!)} 사이 대화가 없어요</p>
          <p className="mt">그 사이 바뀐 결정은 이번 정리에서 놓칠 수 있어요</p>
          {err && <p className="err" role="alert">{err}</p>}
          <div className="foot">
            <button className="btn" onClick={() => upload(undefined, "&gap=true")} disabled={busy}>{busy ? "올리는 중" : "빈틈 있어도 올리기"}</button>
            <button className="btn primary" onClick={reset}>다시 내보내기</button>
          </div>
        </> : stop.code === "OTHER_ROOM" ? <>
          <h1 className="mt" id="stop" tabIndex={-1}>다른 단톡방 대화 같아요</h1>
          <p className="sub">참여자 {stop.authors}명 중 &quot;{stop.team}&quot;{jo(stop.team ?? "", "과", "와")} 겹치는 사람은 {stop.overlap}명이에요</p>
          <p className="mt">이 파일은 정리하지 않고 지워요. 무료 횟수는 줄지 않아요</p>
          {err && <p className="err" role="alert">{err}</p>}
          <div className="foot">
            <button className="btn" onClick={() => upload(undefined, "&other=true")} disabled={busy}>{busy ? "올리는 중" : "그래도 올리기"}</button>
            <button className="btn primary" onClick={reset}>다른 파일 고르기</button>
          </div>
        </> : <>
          <h1 className="mt" id="stop" tabIndex={-1}>새로 넣을 메시지가 없어요</h1>
          <p className="sub">이미 올린 메시지이거나 ‘내 메시지 빼기’를 한 팀원의 메시지예요{stop.until && ` (지난번 대화는 ${at(stop.until)}까지)`}</p>
          <p className="mt">무료 횟수는 줄지 않아요</p>
          <div className="foot"><button className="btn primary" onClick={reset}>알겠어요</button></div>
        </>}
      </main>
    )
  }

  return (
    <main id="main" className="body">
      <h1 className="mt">대화 올리기</h1>
      {isLocked(team) ? <p className="sub">{isEnded(team) ? "끝난 팀이라 더 올리거나 정리할 수 없어요" : "삭제가 예약된 팀이라 더 올리거나 정리할 수 없어요"}</p> : <>
      {plan && <p className="sub">{plan.plan === "PAID" ? "결제한 팀이에요" : plan.billing ? `무료로 ${Math.max(0, plan.freeLimit - plan.used)}번 더 올릴 수 있어요` : `지금은 무료로 쓰는 기간이에요 (${plan.used}번 올림)`}</p>}
      <div className="seg" role="radiogroup" aria-label="올리는 방식" onKeyDown={arrowKeys}>
        {([["file", "카톡 파일"], ["paste", "붙여넣기"], ["meeting", "회의 기록"]] as const).map(([k, l]) =>
          <button key={k} role="radio" aria-checked={mode === k} tabIndex={mode === k ? 0 : -1} className={mode === k ? "on" : ""} onClick={() => { setMode(k); setText(""); setFileName(""); setErr(null); setTold(false); setAbroad(false) }}>{l}</button>)}
      </div>
      <form onSubmit={upload}>
        {mode === "file" && <>
          {/* B1 누가 보는지·원문을 얼마나 두는지, 내보내는 순서 */}
          <div className="list mt">
            <div className="stat"><span>볼 수 있는 사람</span><b>승인된 팀원만</b></div>
            {team && <div className="stat"><span>원문 보관</span><b>{day(team.rawPurgeOn)}까지</b></div>}
          </div>
          <h2>카카오톡에서</h2>
          <ol className="steps"><li>단톡방 오른쪽 위 메뉴, 설정</li><li>대화 내보내기, 텍스트만 보내기</li><li>공유할 앱에서 팀로그 고르기</li></ol>
          <p className="help">아이폰은 &lsquo;파일에 저장&rsquo; 뒤 아래에서 파일을 골라요</p>
          <div className={"field drop" + (over ? " over" : "")}
            onDragOver={e => { e.preventDefault(); if (busy) e.dataTransfer.dropEffect = "none"; else setOver(true) }} onDragLeave={e => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setOver(false) }}
            onDrop={e => {
              e.preventDefault(); setOver(false)
              const f = e.dataTransfer.files
              if (busy || !f.length) return
              const input = document.getElementById("f") as HTMLInputElement | null
              if (input) input.files = f // 칸에도 놓은 파일이 보이게
              pick(f[0])
            }}>
            <label htmlFor="f">카톡에서 내보낸 대화 파일(.txt)<span className="wide-only">을 여기에 끌어다 놓거나 고르세요</span></label>
            <input id="f" type="file" accept=".txt,text/plain" className="input" style={{ paddingTop: 10 }} onChange={e => { pick(e.target.files?.[0]); e.target.value = "" }} />
            <p className="help" role="status">{fileName && `고른 파일: ${fileName}`}</p>
          </div>
        </>}
        {mode === "paste" && <>
          <div className="field"><label htmlFor="d">대화한 날</label><input id="d" type="date" className="input" value={date} max={today()} onChange={e => setDate(e.target.value)} /></div>
          <div className="field"><label htmlFor="p">복사한 대화</label><textarea id="p" className="input" required value={text} onChange={e => { if (e.target.value.length > 300_000) { setErr("글이 너무 길어요. 30만 자씩 나눠서 올려 주세요"); return } setErr(null); setText(e.target.value) }} placeholder="[민재] [오후 9:31] 발표는 17일로 하자" /></div>
        </>}
        {mode === "meeting" && <>
          <div className="field"><label htmlFor="s">회의 시작</label><input id="s" type="datetime-local" className="input" value={start} max={today() + "T23:59"} onChange={e => setStart(e.target.value)} /></div>
          <fieldset className="field"><legend>참석한 팀원</legend>
            {namesErr ? <p className="help">팀원 이름을 불러오지 못했어요. <button type="button" className="btn sm" onClick={() => setNamesErr(false)}>다시 불러오기</button></p> : names === null ? <div className="skel" /> : names.length === 0 ? <p className="help">대화 속 이름이 이어진 팀원이 없어요. 팀 밖 참석자 칸에 적어 주세요</p>
              : <div className="chips" style={{ flexWrap: "wrap", overflow: "visible" }}>{names.map(n => <button key={n} type="button" aria-pressed={att.includes(n)} className={`chip${att.includes(n) ? " on" : ""}`} onClick={() => setAtt(a => a.includes(n) ? a.filter(x => x !== n) : [...a, n])}>{n}</button>)}</div>}
          </fieldset>
          <div className="field"><label htmlFor="x">팀 밖 참석자 (선택)</label><input id="x" className="input" value={ext} onChange={e => setExt(e.target.value)} placeholder="교수님" /></div>
          <button type="button" id="tg-open" className="btn ghost sm" onClick={() => setGuide(true)}>받아쓰기 글은 어디서 구하나요</button>
          {guide && <Sheet label="tg" onClose={() => setGuide(false)} fallback={() => document.getElementById("tg-open")}>
            <h2 id="tg" style={{ marginTop: 0 }}>쓰는 앱에서 받아쓰기 꺼내기</h2>
            <p className="sub">2026년 12월 기준이에요. 앱 버전에 따라 메뉴 이름이 다를 수 있어요</p>
            <div className="list mt">
              <div className="row" style={{ display: "block" }}><b>클로바노트</b><p className="sub" style={{ margin: "4px 0 0" }}>노트를 열고 오른쪽 위 메뉴에서 음성 기록 다운로드, 텍스트(.txt)로 받아 파일로 올려요</p></div>
              <div className="row" style={{ display: "block" }}><b>아이폰 음성 메모</b><p className="sub" style={{ margin: "4px 0 0" }}>iOS 18부터 받아쓰기가 돼요. 녹음을 열고 더보기(…)에서 받아쓰기를 복사해 아래 칸에 붙여 넣어요</p></div>
              <div className="row" style={{ display: "block" }}><b>갤럭시 음성 녹음</b><p className="sub" style={{ margin: "4px 0 0" }}>녹음 파일에서 텍스트 변환을 한 뒤 글을 복사해 붙여 넣어요. 삼성 계정 로그인과 인터넷 연결이 필요해요</p></div>
              <div className="row" style={{ display: "block" }}><b>Zoom</b><p className="sub" style={{ margin: "4px 0 0" }}>클라우드 녹화에서 오디오 받아쓰기(.vtt)를 내려받아 파일로 올려요. 녹화 전에 받아쓰기를 켜 둬야 만들어져요</p></div>
              <div className="row" style={{ display: "block" }}><b>다른 앱</b><p className="sub" style={{ margin: "4px 0 0" }}>받아쓰기를 .txt, .vtt, .srt로 저장하거나 글을 복사해 붙여 넣어요</p></div>
            </div>
            <div className="foot"><button type="button" className="btn primary block" onClick={() => setGuide(false)}>닫기</button></div>
          </Sheet>}
          <div className="field"><label htmlFor="mf">받아쓰기 파일 (선택)</label>
            <input id="mf" type="file" accept=".txt,.vtt,.srt,text/plain,text/vtt" className="input" style={{ paddingTop: 10 }} onChange={async e => {
              const input = e.target, f = input.files?.[0]
              input.value = "" // 같은 파일을 고쳐 다시 고를 수 있게
              if (!f) return
              if (f.size > 2_000_000) { setErr("2MB보다 작은 받아쓰기 파일만 올릴 수 있어요"); return }
              if (text.trim() && !window.confirm("받아쓰기 칸에 쓴 글을 이 파일 내용으로 바꿀까요?")) return
              setErr(null)
              try { const x = transcriptText(await readText(f), f.name); if (x.length > 300_000) { setErr("글이 너무 길어요. 30만 자씩 나눠서 올려 주세요"); return }; setText(x) } catch { setErr("파일을 읽지 못했어요. 다시 골라 주세요") }
            }} />
            <p className="help">받아쓰기 앱에서 내보낸 글(.txt, .vtt, .srt)을 고르면 아래 칸에 넣어요</p></div>
          <div className="field"><label htmlFor="m">받아쓰기 결과</label><textarea id="m" className="input" required value={text} onChange={e => { if (e.target.value.length > 300_000) { setErr("글이 너무 길어요. 30만 자씩 나눠서 올려 주세요"); return } setErr(null); setText(e.target.value) }} placeholder={"민재 00:01\n발표는 17일로 하죠"} /></div>
        </>}
        {chat && up.failed ? <div className="info" role="alert"><span>올릴 수 있는 때를 불러오지 못했어요</span><button type="button" className="btn sm" onClick={up.retry}>다시 불러오기</button></div>
        : wait && (from === null
          ? <div className="info"><span>{team?.role === "ORGANIZER" ? "단톡방에 먼저 알려 주세요" : "정리 담당이 단톡방에 알린 뒤 올릴 수 있어요. 정리 담당에게 부탁해 주세요"}</span>
              {team?.role === "ORGANIZER" && <Link className="btn sm" href={`/teams/${t}/notice`}>알릴 메시지</Link>}</div>
          : <div className="info"><span>단톡방에 알린 지 6시간 뒤({new Date(from!).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "long", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })})부터 올릴 수 있어요</span></div>)}
        <div className="list mt">
          <Check on={told} onClick={() => setTold(v => !v)}>{chat ? "이 단톡에 참여하고 있고, 단톡에 팀로그를 쓴다고 미리 알렸어요" : "참석자 모두에게 녹음과 정리를 알렸어요"}</Check>
          <Check on={abroad} onClick={() => setAbroad(v => !v)}>정리를 위해 {chat ? "대화를" : "회의 내용을"} 해외 AI 서비스로 보내는 데 동의해요(국외 이전)</Check>
        </div>
        {err && <p className="err" role="alert">{err}</p>}
        {!busy && !wait && (!text || !told || !abroad) && <p className="help mt">{!text ? (mode === "file" ? (!told || !abroad ? "파일을 고르고 위 두 가지에 체크하면" : "파일을 고르면") : (!told || !abroad ? "내용을 넣고 위 두 가지에 체크하면" : "내용을 넣으면")) : "위 두 가지에 체크하면"} 올릴 수 있어요</p>}
        <button className="btn primary block mt" disabled={busy || !text || !told || !abroad || wait || chat && from === undefined}><Icon n="up" />{busy ? "올리는 중" : "올리기"}</button>
      </form>
      <p role="status" className="sr-only">{result}</p>{/* R88: 알림 영역은 늘 두고 글만 바꾼다(새로 끼우면 못 읽는 화면 읽기가 있음) */}
      {result && <div className="info"><span>{result}</span>{job?.status === "DONE" && !!job.total && !watch && <button className="btn sm" onClick={() => setWatch(true)}>결과 보기</button>}</div>}
      <h2>정리</h2>
      <p className="sub" style={{ marginTop: 0 }}>올린 대화에서 바뀐 결정과 할 일을 찾아요. 대화가 많으면 몇 분 걸려요</p>
      {job?.status === "RUNNING" && !watch
        ? <div className="info mt"><span><span role="status">정리하는 중</span><span aria-hidden="true">{job.total ? ` (${job.done.toLocaleString()}/${job.total.toLocaleString()})` : ""}</span></span><button className="btn sm" onClick={() => setWatch(true)}>진행 보기</button></div>
        : job?.status === "FAILED" && !watch
        ? <div className="info mt" role="alert"><span>정리를 끝내지 못했어요</span><button className="btn sm" onClick={summarize} disabled={busy}>다시 시도</button></div>
        : <button className={`btn${result ? " primary" : ""} block mt`} onClick={summarize} disabled={busy}><Icon n="refresh" />{busy ? "시작하는 중" : "지금 정리하기"}</button>}
      </>}
      {!isLocked(team) && <Link className="row go list mt" href={`/teams/${t}/record`}><span>메시지 하나로 결정 기록</span><Icon n="chev" /></Link>}
      <h2>올린 기록</h2>
      {sources && sources.length >= 50 && <p className="sub">최근 50개만 보여요</p>} {/* R96: 서버가 50개까지 준다 */}
      {srcErr ? <div className="info" role="alert"><span>올린 기록을 못 불러왔어요</span><button className="btn sm" onClick={() => setSrcTry(n => n + 1)}>다시 불러오기</button></div> :
        sources === null ? <div className="skel" /> : sources.length === 0 ? <p className="sub">아직 올린 대화가 없어요</p> : (
        wide ? (
        <div style={{ overflowX: "auto" }}><table className="tbl" aria-label="올린 기록">
          <thead><tr><th>종류</th><th>올린 때</th><th>대화 범위</th><th>메시지</th><th>올린 사람</th></tr></thead>
          <tbody>{sources.map(x => (
            <tr key={x.id}><td>{KIND[x.kind] ?? x.kind}</td><td>{day(x.uploadedAt)} {x.uploadedAt.slice(11, 16)}</td>
              <td>{x.coveredUntil ? `${day(x.coveredUntil)} ${x.coveredUntil.slice(11, 16)}까지` : "—"}</td><td>{x.messages.toLocaleString()}개</td><td>{x.uploader ?? "—"}</td></tr>
          ))}</tbody>
        </table></div>) :
        <ul className="list plain">
          {sources.map(x => (
            <li key={x.id} className="row">
              <div className="topic"><span>{KIND[x.kind] ?? x.kind}</span><span className="sub" style={{ margin: 0 }}>{day(x.uploadedAt)} {x.uploadedAt.slice(11, 16)}</span></div>
              <div className="sub" style={{ margin: "2px 0 0" }}>
                {x.messages.toLocaleString()}개{x.coveredUntil && `, ${day(x.coveredUntil)} ${x.coveredUntil.slice(11, 16)} 대화까지`}{x.uploader ? `, ${x.uploader}` : ""}
              </div>
            </li>
          ))}
        </ul>
      )}
    </main>
  )
}

/** B4 첫 결과 · B7 지난번 이후 달라진 것: 이번 정리로 바뀐 결정과 새 할 일. 확인 필요는 B5에서 한 장씩 */
type Item = { id: number; task: string; ownerId: number | null; ownerName: string | null; due: string | null; done: boolean; recheck: boolean; decisionId: number | null }
const hm = (s: string) => `${md(s)} ${s.slice(11, 16)}`
function Result({ t, job, onClose }: { t: string; job: Job; onClose: () => void }) {
  const team = useTeam()
  const { toast, view } = useToast()
  const [ds, setDs] = useState<Decision[] | null>(null)
  const [todos, setTodos] = useState<Item[] | null>(null)
  const [why, setWhy] = useState<Record<number, string>>({})
  const [bad, setBad] = useState(false); const [tries, retry] = useState(0)
  const [people, setPeople] = useState<Member[]>([])
  const [skipOwn, setSkipOwn] = useState<number[]>([]) // '모르겠어요'로 넘긴 할 일
  const [owning, setOwning] = useState(false)
  const owningRef = useRef(false) // 같은 순간 두 번 눌러도 한 번만
  useEffect(() => {
    // 둘 다 받아야 보인다(할 일을 못 받았는데 "새 할 일이 없어요"로 보이지 않게)
    Promise.all([api<Decision[]>(`/teams/${t}/decisions`), api<Item[]>(`/teams/${t}/board`)])
      .then(([x, y]) => { setDs(x); setTodos(y); setBad(false) }).catch(() => setBad(true))
    api<Member[]>(`/teams/${t}/members`).then(setPeople).catch(() => {})
  }, [t, tries])
  // C4 이 일은 누가 맡았나요: 정리 담당은 팀원을 고르고, 팀원은 '내가 할게요'만(담당 지정 권한과 같게)
  const org = team?.role === "ORGANIZER"
  async function own(x: Item, m: Member | "me") {
    if (owningRef.current) return
    owningRef.current = true; setOwning(true)
    try {
      if (m === "me") await api(`/teams/${t}/todos/${x.id}/claim`, { method: "POST" })
      else await api(`/teams/${t}/todos/${x.id}/owner`, { method: "PUT", body: { memberId: m.id } })
      toast(m === "me" ? "내가 맡았어요" : "담당을 정했어요")
    } catch (e) { toast((e as Error).message) } finally { owningRef.current = false; setOwning(false); retry(k => k + 1) } // 실패해도 다시 받아 다른 사람이 먼저 맡은 걸 보이게
  }
  // 이번 정리 중에 값이 바뀐 결정: 마지막 바뀐 시각(KST, 초까지)이 정리 시작 뒤
  const since = job.startedAt ? new Date(Date.parse(job.startedAt) + 9 * 3600e3).toISOString().slice(0, 19) : null
  const changed = (ds ?? []).filter(d => d.history.length > 1 && since && (d.historyAt?.at(-1) ?? "") >= since).slice(0, 3)
  useEffect(() => {
    if (!job.first) return
    for (const d of changed) api<{ author: string; at: string }[]>(`/teams/${t}/decisions/${d.id}/evidence`)
      .then(q => q[0] && setWhy(w => ({ ...w, [d.id]: `${md(q[0].at)}, ${q[0].author}` }))).catch(() => {})
  }, [t, job.first, changed.map(d => d.id).join()]) // eslint-disable-line react-hooks/exhaustive-deps
  const check = ds?.filter(d => d.status === "NEEDS_CHECK").length ?? 0
  const link = team?.invite ? `${location.origin}/join/${team.invite}` : null
  const fresh = todos?.filter(x => x.id > (job.todoFrom ?? Infinity)) ?? []
  const by = Object.entries(fresh.reduce<Record<string, number>>((a, x) => { const k = x.ownerName ?? "담당자 없음"; a[k] = (a[k] ?? 0) + 1; return a }, {}))
  const clash = ds?.filter(d => d.status === "CONFIRMED" && d.proposed) ?? []
  const prev = (d: Decision) => <div className="was"><span className="tag prev">이전</span>{d.history.at(-2)}</div>

  const foot = job.first ? <>
    {link
      ? <button className={check > 0 ? "btn ghost" : "btn primary"} onClick={() => (navigator.clipboard?.writeText(link) ?? Promise.reject()).then(() => toast("초대 링크를 복사했어요"), () => toast("복사하지 못했어요. 팀 탭의 초대 링크에서 다시 해 주세요"))}><Icon n="copy" />초대 링크 복사</button>
      : <Link className="btn primary" href={`/teams/${t}`} onClick={onClose}>결정 장부 보기</Link>}
    {check > 0
      ? <Link className="btn primary" href={`/teams/${t}/check`}>확인 필요 {check}개 먼저 보기</Link>
      : link && <Link className="btn ghost" href={`/teams/${t}`} onClick={onClose}>결정 장부 보기</Link>}
  </> : <>
    <Link className="btn primary" href={changed.length ? `/teams/${t}/d/${changed[0].id}` : `/teams/${t}`} onClick={onClose}>{changed.length ? "바뀐 결정 확인하기" : "결정 장부 보기"}</Link>
    {check > 0 && <Link className="btn ghost" href={`/teams/${t}/check`}>확인 필요 {check}개 보기</Link>}
  </>

  return (
    <main id="main" className="body">
      {job.first ? <>
        <h1 className="mt" id="stop" tabIndex={-1}>정리가 끝났어요</h1>
        <p className="sub">{team?.name ? `${team.name}, ` : ""}메시지 {job.total.toLocaleString()}개</p>
      </> : <>
        <h1 className="mt" id="stop" tabIndex={-1}>지난번 이후 달라진 것</h1>
        <p className="sub">새 메시지 {job.total.toLocaleString()}개{job.firstAt && job.lastAt ? `, ${hm(job.firstAt)} ~ ${hm(job.lastAt)}` : ""}</p>
      </>}
      {bad && !ds ? <div className="list mt"><div className="row">결과를 불러오지 못했어요 <button className="btn sm" onClick={() => retry(k => k + 1)}>다시 불러오기</button></div></div>
        : ds === null ? <div className="skel mt" style={{ height: 180 }} /> : job.first ? <>
        {changed.length > 0 && <>
          <h2>중간에 바뀐 결정</h2>
          {changed.map(d => <Link key={d.id} href={`/teams/${t}/d/${d.id}`} className="list row mt" style={{ display: "block" }}>
            <div className="topic">{d.topic}</div>
            <div className="now">{d.value}</div>
            {prev(d)}
            {why[d.id] && <div className="sub" style={{ margin: "6px 0 0" }}>{why[d.id]}</div>}
          </Link>)}
        </>}
        <div className="list mt">
          <div className="stat"><span>찾은 결정</span><b>{ds.length}개</b></div>
          {todos !== null && <div className="stat"><span>찾은 할 일</span><b>{todos.length}개</b></div>}
          <div className="stat"><span>확인이 필요한 것</span><b>{check}개</b></div>
        </div>
        {check > 0 && <p className="sub mt">AI가 확신하지 못한 {check}개는 &quot;확인 필요&quot;에 따로 모았어요</p>}
      </> : <>
        <div className="list mt">
          {changed.length === 0 && fresh.length === 0 && clash.length === 0 && <div className="row">바뀐 결정과 새 할 일이 없어요</div>}
          {changed.map(d => {
            const n = todos?.filter(x => x.decisionId === d.id && x.recheck).length ?? 0
            return <div key={d.id} className="row">
              <div className="topic"><span>바뀐 결정</span>{d.status === "NEEDS_CHECK" && <span className="tag">확인 필요</span>}</div>
              <div className="now">{d.topic}: {d.value}</div>
              {prev(d)}
              {n > 0 && <p className="sub" style={{ margin: "6px 0 0" }}>걸린 할 일 {n}개에 &quot;다시 확인&quot;을 붙였어요</p>}
            </div>
          })}
          {fresh.length > 0 && fresh.length > 5 && <div className="row">
            <div className="topic">새 할 일 {fresh.length}개</div>
            <div className="now">{by.map(([k, n]) => `${k} ${n}개`).join(", ")}</div>
            {fresh.some(x => x.ownerId == null) && <p className="sub" style={{ margin: "6px 0 0" }}>담당은 할 일 탭에서 정해요</p>}
          </div>}
          {fresh.length > 0 && fresh.length <= 5 && fresh.map(x => {
            const ask = x.ownerId == null && !x.done && !skipOwn.includes(x.id) && !isLocked(team)
            return <div key={x.id} className="row">
              <div className="topic">{ask ? "이 일은 누가 맡았나요?" : "할 일"}</div>
              <div className="now">{x.task}{!ask && `, ${x.ownerName ?? "담당자 없음"}`}{x.due && !ask ? `, ${day(x.due)}` : ""}</div>
              {ask && <div className="chips mt" style={{ flexWrap: "wrap", overflow: "visible" }} role="group" aria-label={`${x.task} 담당`}>
                {org ? people.map(m => <button key={m.id} type="button" className="chip" aria-busy={owning || undefined} onClick={() => own(x, m)}>{m.chatName ?? m.writtenName}</button>)
                  : <button type="button" className="chip" aria-busy={owning || undefined} onClick={() => own(x, "me")}>내가 할게요</button>}
                <button type="button" className="chip" onClick={() => setSkipOwn(v => [...v, x.id])}>모르겠어요</button>
              </div>}
            </div>
          })}
          {clash.length > 0 && <div className="row">
            <div className="topic">결정과 어긋난 말 {clash.length}개</div>
            <div className="now">&ldquo;{clash[0].proposed}&rdquo;</div>
            <p className="sub" style={{ margin: "6px 0 0" }}>확인된 결정: {clash[0].value}</p>
          </div>}
        </div>
        {link && <p className="sub mt">팀원은 같은 초대 링크로 들어와 새 내용을 봐요</p>}
      </>}
      {view}
      <div className="foot col">{foot}</div>
    </main>
  )
}
