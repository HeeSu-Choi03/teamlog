"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { api, day, type Decision, type Quote } from "@/lib/api"
import { Icon } from "@/components/Icon"

/** 검색어 강조: 대소문자 무시, 처음 나온 곳들만 <mark> */
export function Hi({ text, q }: { text: string; q: string }) {
  const k = q.trim().toLowerCase()
  if (!k) return <>{text}</>
  const out: React.ReactNode[] = []
  let i = 0, j: number
  while ((j = text.toLowerCase().indexOf(k, i)) >= 0) { out.push(text.slice(i, j), <mark key={j}>{text.slice(j, j + k.length)}</mark>); i = j + k.length }
  out.push(text.slice(i))
  return <>{out}</>
}

/** 근거 인용 하나(가장 최근: 지금 값을 만든 말일 가능성이 크다) */
function LastQuote({ t, id }: { t: string; id: number }) {
  const [q, setQ] = useState<Quote | null>(null)
  useEffect(() => { api<Quote[]>(`/teams/${t}/decisions/${id}/evidence`).then(x => setQ(x.findLast(y => y.body) ?? null)).catch(() => {}) }, [t, id])
  if (!q) return null
  return <blockquote className="quote mt">&ldquo;{q.body}&rdquo;<span className="sub" style={{ display: "block", margin: 0 }}>{q.author}, {day(q.at)} {q.at.slice(11, 16)}</span></blockquote>
}

/** B16 물어보기 답: 답한 결정마다 값·이전 값·근거·결정 보기. 장부에 없으면 그렇게 말한다 */
export function AnswerCard({ t, answer, ds }: { t: string; answer: { text: string; decisionIds: number[] }; ds: Decision[] }) {
  const used = answer.decisionIds.map(id => ds.find(d => d.id === id)).filter((d): d is Decision => !!d).slice(0, 3)
  if (used.length === 0) return (
    <div className="answer" aria-live="polite">
      <b>장부에 없어요</b>
      <p className="sub" style={{ margin: 0 }}>{answer.decisionIds.length ? answer.text : "팀에 직접 물어봐 주세요"}</p>
    </div>
  )
  return (
    <div aria-live="polite">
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
            <Link className="btn sm mt" href={`/teams/${t}/d/${d.id}`}>결정 보기</Link>
          </div>
        )
      })}
    </div>
  )
}
