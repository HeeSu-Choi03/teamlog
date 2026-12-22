"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useParams, useRouter } from "next/navigation"
import { api, UPLOAD_CONSENT, type Decision, type Member } from "@/lib/api"
import { Check } from "@/components/Check"
import { useTeam, useUploadsFrom } from "@/components/team"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

const NEW = "new"

/** B18 메시지 1개로 결정 기록: 카톡에서 복사한 메시지 하나를 근거로, 다른 팀원이 확인하면 확정 */
export default function Record() {
  const { t } = useParams<{ t: string }>()
  const router = useRouter()
  const team = useTeam()
  const [ds, setDs] = useState<Decision[] | null>(null)
  const [text, setText] = useState("")
  const [author, setAuthor] = useState("")
  const [names, setNames] = useState<string[]>([])
  // 메시지 시각(기기 시간 기준 지금, 분까지). 실제로 말한 때를 적어야 이후 대화가 값을 바로잡을 수 있다
  // 서버는 한국 시각으로 읽으니 기기 시간대와 상관없이 KST 지금
  const [at, setAt] = useState(() => new Date(Date.now() + 9 * 36e5).toISOString().slice(0, 16))
  const [onlyEvidence, setOnlyEvidence] = useState<number | null>(null)
  const [pick, setPick] = useState(NEW)
  const [topic, setTopic] = useState("")
  const [value, setValue] = useState("")
  const [busy, setBusy] = useState(false)
  const [failT, setFailT] = useState<string | null>(null) // 실패한 팀(팀을 바꾸면 저절로 풀림)
  const [tries, setTries] = useState(0)
  const loadFail = failT === t
  const [err, setErr] = useState<string | null>(null)
  // 단톡 메시지를 붙여 넣는 것이라 대화 올리기와 같은 두 가지 동의, 단톡방에 알린 지 6시간 뒤부터
  const [told, setTold] = useState(false); const [abroad, setAbroad] = useState(false)
  const up = useUploadsFrom(t)
  const from = up.from
  const wait = up.waiting || up.failed
  useEffect(() => {
    // 못 불러왔는데 '결정 없음·말한 사람은 나'로 보이면 중복 결정·잘못된 작성자가 생긴다: 실패는 따로 알리고 기록을 막는다
    // CR#94: 둘 다 받은 뒤에야 막기를 푼다(다시 불러오는 동안 기록 버튼이 먼저 열리지 않게)
    Promise.all([api<Decision[]>(`/teams/${t}/decisions`), api<Member[]>(`/teams/${t}/members`)])
      .then(([x, ms]) => { setDs(x); setNames(ms.map(m => m.chatName ?? m.writtenName)); setFailT(null) }).catch(() => setFailT(t))
  }, [t, tries])
  useEffect(() => {
    // 공유로 들어오면 ?text= 로 메시지를 채운다
    const q = new URLSearchParams(window.location.search).get("text")
    if (q) Promise.resolve().then(() => setText(q.slice(0, 2000)))
  }, [])

  const cur = ds?.find(d => String(d.id) === pick)
  const name = pick === NEW ? topic : cur?.topic ?? ""

  // 공유로 바로 열렸으면 돌아갈 곳이 없으니 팀 첫 화면으로
  const close = () => window.history.length > 1 ? router.back() : router.replace(`/teams/${t}`)

  async function save(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setErr(null)
    try {
      const r = await api<{ id: number | null; applied: boolean }>(`/teams/${t}/notes?consent=${UPLOAD_CONSENT}`, { body: { text, author, topic: name, value, at } })
      if (!r.applied && r.id) { setOnlyEvidence(r.id); setBusy(false); return }
      router.push(r.id ? `/teams/${t}/d/${r.id}` : `/teams/${t}`)
    } catch (x) { setErr((x as Error).message); setBusy(false) }
  }

  if (onlyEvidence) return (
    <main id="main" className="body plain">
      <h1 className="mt">근거로만 붙였어요</h1>
      <p className="sub">그 뒤에 말한 값이 이미 있어서 결정 값은 그대로예요</p>
      <Link className="btn primary block mt" href={`/teams/${t}/d/${onlyEvidence}`}>결정 보기</Link>
    </main>
  )
  if (team?.ended || team?.deletionAt) return <main id="main" className="body"><p className="sub mt">{team.ended ? "끝난 팀이라 기록할 수 없어요" : "삭제가 예약된 팀이라 기록할 수 없어요"}</p></main>
  return (
    <main id="main" className="body plain">
      <button className="back" onClick={close}><Icon n="back" />닫기</button>
      <h1>결정으로 기록</h1>
      <form onSubmit={save}>
        <div className="field">
          <label htmlFor="msg">메시지</label>
          <textarea id="msg" className="input" rows={3} required maxLength={2000} value={text} onChange={e => setText(e.target.value)} placeholder="카톡에서 길게 눌러 복사한 메시지" />
        </div>
        <div className="field">
          <label htmlFor="who">말한 사람</label>
          <select id="who" className="input" value={author} onChange={e => setAuthor(e.target.value)}>
            <option value="">나</option>
            {names.map(n => <option key={n} value={n}>{n}</option>)}
          </select>
        </div>
        <div className="field">
          <label htmlFor="at">말한 때</label>
          <input id="at" type="datetime-local" className="input" required value={at} onChange={e => setAt(e.target.value)} />
        </div>
        <div className="field">
          <label htmlFor="dec">어떤 결정인가요</label>
          <select id="dec" className="input" value={pick} onChange={e => setPick(e.target.value)} disabled={ds === null}>
            {ds?.map(d => <option key={d.id} value={d.id}>{d.topic} (지금: {d.value})</option>)}
            <option value={NEW}>새 결정</option>
          </select>
        </div>
        {pick === NEW && (
          <div className="field">
            <label htmlFor="topic">결정 이름</label>
            <input id="topic" className="input" required maxLength={100} value={topic} onChange={e => setTopic(e.target.value)} placeholder="예: 최종 발표일" />
          </div>
        )}
        <div className="field">
          <label htmlFor="val">바뀐 내용</label>
          <input id="val" className="input" required maxLength={200} value={value} onChange={e => setValue(e.target.value)} placeholder="예: 12월 17일(목) 15시" />
          <p className="help">확인 필요로 기록되고, 팀원이 맞다고 하면 확인된 결정이 돼요</p>
        </div>
        {up.failed ? <div className="info" role="alert"><span>기록할 수 있는 때를 불러오지 못했어요</span><button type="button" className="btn sm" onClick={up.retry}>다시 불러오기</button></div>
        : wait && <div className="info"><span>{from === null ? (team?.role === "ORGANIZER" ? "단톡방에 먼저 알려 주세요" : "정리 담당이 단톡방에 알린 뒤 기록할 수 있어요")
          : `단톡방에 알린 지 6시간 뒤(${new Date(from!).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "long", day: "numeric", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })})부터 기록할 수 있어요`}</span>
          {from === null && team?.role === "ORGANIZER" && <Link className="btn sm" href={`/teams/${t}/notice`}>알릴 메시지</Link>}</div>}
        <div className="list mt">
          <Check on={told} onClick={() => setTold(v => !v)}>이 단톡에 참여하고 있고, 단톡에 팀로그를 쓴다고 미리 알렸어요</Check>
          <Check on={abroad} onClick={() => setAbroad(v => !v)}>정리를 위해 대화를 해외 AI 서비스로 보내는 데 동의해요(국외 이전)</Check>
        </div>
        {loadFail && <LoadError what="결정과 팀원을" retry={() => setTries(n => n + 1)} />}
        {err && <p className="err" role="alert">{err}</p>}
        {!busy && !loadFail && !wait && (!told || !abroad || !text.trim() || !name.trim() || !value.trim()) && <p className="help">메시지와 결정을 다 적고 두 가지 동의에 체크하면 기록할 수 있어요</p>}
        <div className="foot">
          <button type="button" className="btn" onClick={close}>취소</button>
          <button className="btn primary" disabled={busy || loadFail || wait || !told || !abroad || !text.trim() || !name.trim() || !value.trim()}>{busy ? "기록하는 중" : "기록하기"}</button>
        </div>
      </form>
    </main>
  )
}
