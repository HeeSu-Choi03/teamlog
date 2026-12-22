"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { api, day, type Decision, type Quote } from "@/lib/api"
import { Icon } from "@/components/Icon"

/** 검색어 강조: 대소문자 무시, 처음 나온 곳들만 <mark> */
export function Hi({ text, q }: { text: string; q: string }) {
  const k = q.trim()
  if (!k) return <>{text}</>
  // 원문에서 바로 찾는다(소문자로 바꾸면 길이가 달라지는 글자가 있어 위치가 어긋난다)
  const alt = k.split(/\s+/).map(w => w.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|") // 낱말마다(검색과 같게)
  const parts = text.split(new RegExp(`(${alt})`, "gi"))
  return <>{parts.map((x, i) => i % 2 ? <mark key={i}>{x}</mark> : x)}</>
}

/** 근거 인용 하나(가장 최근: 지금 값을 만든 말일 가능성이 크다. 서버가 최근 것부터 준다) */
function LastQuote({ t, id }: { t: string; id: number }) {
  const [q, setQ] = useState<Quote | null>(null)
  useEffect(() => { api<Quote[]>(`/teams/${t}/decisions/${id}/evidence`).then(x => setQ(x.find(y => y.body) ?? null)).catch(() => {}) }, [t, id])
  if (!q) return null
  return <blockquote className="quote mt">&ldquo;{q.body}&rdquo;<span className="sub" style={{ display: "block", margin: 0 }}>{q.author}, {day(q.at)} {q.at.slice(11, 16)}</span></blockquote>
}

/** B16 물어보기 답: 답한 결정마다 값·이전 값·근거·결정 보기. 장부에 없으면 그렇게 말한다 */
export function AnswerCard({ t, answer, ds, hide }: { t: string; answer: { text: string; decisionIds: number[]; error?: boolean }; ds: Decision[]; hide: boolean }) {
  if (answer.error) return <p className="err">{answer.text}</p> // 바깥 aria-live 영역이 읽는다(두 번 읽히지 않게)
  // 팀원 화면에서 숨긴 '확인 필요' 결정은 답 카드로도 보이지 않는다
  const used = answer.decisionIds.map(id => ds.find(d => d.id === id)).filter((d): d is Decision => !!d && !(hide && d.status === "NEEDS_CHECK")).slice(0, 3)
  if (used.length === 0) return (
    <div className="answer">
      <b>장부에 없어요</b>
      <p className="sub" style={{ margin: 0 }}>팀에 직접 물어봐 주세요</p>
    </div>
  )
  return (
    <div>
      <p className="meta">AI가 장부를 보고 쓴 답이에요</p>{/* R155: 사람이 확인한 값과 구분 */}
      <p className="answer">{answer.text}</p>
      {used.map(d => {
        const prev = d.history.length > 1 ? d.history[d.history.length - 2] : null
        const at = d.historyAt?.[d.historyAt.length - 1]
        return (
          <div key={d.id} className="answer">
            <div className="topic"><span>{d.topic}</span>{d.status === "CONFIRMED" && <span className="tag ok"><Icon n="check" />{d.confirmedBy ? `${d.confirmedBy} 확인` : "확인됨"}</span>}
              {d.status === "NEEDS_CHECK" && <span className="tag">확인 필요</span>}</div>
            <div className="now">{d.value}</div>
            {prev && <p className="sub" style={{ margin: "4px 0 0" }}><span className="was">{prev}</span>에서{at ? ` ${day(at)}에` : ""} 바뀜</p>}
            <LastQuote t={t} id={d.id} />
            <Link className="btn sm mt" href={`/teams/${t}/d/${d.id}`} aria-label={`${d.topic} 결정 보기`}>결정 보기</Link>
          </div>
        )
      })}
    </div>
  )
}
