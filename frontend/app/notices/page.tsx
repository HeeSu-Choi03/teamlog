"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api, day, kstToday, jo } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

type Notice = {
  id: number; teamId: number; team: string; kind: string; who: string | null; memberId: number | null; pending: boolean
  decisionId: number | null; topic: string | null; value: string | null
  decisions: number | null; todos: number | null; at: string; unread: boolean
}


function line(n: Notice): React.ReactNode {
  const who = n.who ? <><b>{n.who}</b>님이</> : "팀원이"
  switch (n.kind) {
    case "JOIN_REQUEST": return n.pending ? <>{who} 팀에 들어오려 해요</> : <>{who} 팀에 들어오려 했어요</>
    case "JOINED": return <>{who} 팀에 들어왔어요</>
    case "SUMMARIZED": {
      const got = [n.decisions ? `결정 ${n.decisions}개` : "", n.todos ? `할 일 ${n.todos}개` : ""].filter(Boolean).join(", ")
      return got ? <>정리가 끝났어요. {got}가 새로 나왔어요</> : <>정리가 끝났어요</>
    }
    // 결정 아님으로 뺀 결정은 주제·값이 안 온다
    case "PROPOSED": return n.topic == null ? <>장부에서 뺀 결정에 새 값이 나왔어요</> : <><b>{n.topic}</b>{jo(n.topic ?? "", "이", "가")} <b>바뀌었을 수 있어요</b>(확인 필요)</>
    case "RECHECK": return n.topic == null ? <>결정이 바뀌어서 내 할 일 &ldquo;{n.value}&rdquo;{jo(n.value ?? "", "을", "를")} <b>다시 확인</b>해야 해요</> : <><b>{n.topic}</b>{jo(n.topic ?? "", "이", "가")} 바뀌어서 내 할 일 &ldquo;{n.value}&rdquo;{jo(n.value ?? "", "을", "를")} <b>다시 확인</b>해야 해요</>
    case "DELETION": return n.value === "CANCELED" ? <>{who} 팀 삭제 예약을 취소했어요. 기록은 그대로 남아요</> : <>{who} 팀 삭제를 예약했어요. {n.value ? day(n.value) : "7일 뒤"}에 모든 기록을 지워요</>
    case "PURGE_SOON": return <>팀 기록이 <b>{n.value ? day(n.value) : "곧"}</b>에 지워져요. 남겨 둘 것은 팀 탭에서 내보내 주세요</>
    // R180: 마감 전날 생긴 알림이라, 날이 바뀌어 남아 있으면 오늘 마감
    case "DUE_SOON": return <>내 할 일 &ldquo;{n.value}&rdquo; <b>{new Date(new Date(n.at).getTime() + 9 * 3600e3).toISOString().slice(0, 10) < kstToday() ? "오늘 마감" : "내일 마감"}</b>이에요</>
    case "CONFIRMED": { if (n.topic == null) return <>{who} 결정을 확인했어요. 지금은 장부에서 뺀 결정이에요</>; const q = `${n.topic}: ${n.value}`; return <>{who} &ldquo;{q}&rdquo;{jo(n.value ?? "", "을", "를")} 맞다고 확인했어요</> }
    case "UNCONFIRMED": return n.topic == null ? <>{who} 확인된 결정의 확인을 풀었어요. 지금은 장부에서 뺀 결정이에요</> : <>{who} <b>{n.topic}</b>의 확인을 풀었어요. 다시 확인 필요로 돌아갔어요</>
    default: return <>새 알림이 있어요</> // 화면이 모르는 새 종류도 빈 줄로 그리지 않게
  }
}

function href(n: Notice) {
  const b = `/teams/${n.teamId}`
  if (n.kind === "RECHECK" || n.kind === "DUE_SOON") return `${b}/todos`
  if (n.decisionId) return `${b}/d/${n.decisionId}`
  if (n.kind === "JOIN_REQUEST" || n.kind === "JOINED") return `${b}/team?s=members`
  if (n.kind === "DELETION" || n.kind === "PURGE_SOON") return `${b}/team`
  return b
}


/** B13 알림: 오늘 / 이번 주 / 그 전. 읽지 않은 것만 점, 열면 모두 읽음 */
export default function Notices() {
  const router = useRouter()
  const [list, setList] = useState<Notice[] | null>(null)
  const [err, setErr] = useState(false)
  useEffect(() => {
    // 보여 준 것 중 가장 새 알림까지만 읽음(그사이 생긴 것은 다음에 새 알림으로)
    api<Notice[]>("/notices").then(x => { setList(x); if (x.some(n => n.unread)) api("/notices/seen", { body: { upTo: Math.max(...x.map(n => n.id)) } }).catch(() => {}) }).catch(() => setErr(true))
  }, [])

  const today = kstToday()
  const weekAgo = new Date(Date.parse(today) - 6 * 864e5).toISOString().slice(0, 10)
  const groups: [string, Notice[]][] = list ? [
    ["오늘", list.filter(n => n.at.slice(0, 10) >= today)],
    ["이번 주", list.filter(n => n.at.slice(0, 10) < today && n.at.slice(0, 10) >= weekAgo)],
    ["그 전", list.filter(n => n.at.slice(0, 10) < weekAgo)],
  ] : []

  return (
    <main id="main" className="body plain">
      <button className="back" onClick={() => history.length > 1 ? router.back() : router.push("/")}><Icon n="back" />닫기</button>
      <h1>알림</h1>
      <Link className="row go list mt" href="/me/notifications"><span>휴대폰으로도 받기</span><Icon n="chev" /></Link>
      {err ? <LoadError what="알림을" />
        : list === null ? <><div className="skel" /><div className="skel" /></>
        : list.length === 0 ? <p className="sub">아직 알림이 없어요</p>
        : groups.filter(([, xs]) => xs.length).map(([label, xs]) => (
          <section key={label}>
            <h2 className="gh">{label}</h2>
            <ul className="list plain">
              {xs.map(n => (
                <li key={n.id}>
                  <Link href={href(n)} className={`row note${n.unread ? " new" : ""}`}>
                    {n.unread && <><span className="dot" aria-hidden /><span className="sr-only">새 알림, </span></>}
                    <span className="txt">{line(n)}</span>
                    <span className="meta">{n.team}, {label === "오늘" ? n.at.slice(11, 16) : day(n.at)}</span>
                    {n.kind === "JOIN_REQUEST" && n.pending && <span className="btn sm" style={{ alignSelf: "flex-start", marginTop: 8 }}>승인 요청 보기</span>}
                  </Link>
                </li>
              ))}
            </ul>
          </section>
        ))}
    </main>
  )
}
