"use client"
import { useCallback, useContext, useEffect, useRef, useState } from "react"
import Link from "next/link"
import { useParams, useRouter } from "next/navigation"
import { api, type Team } from "@/lib/api"
import { useTeam, TeamRefresh } from "@/components/team"
import { Icon } from "@/components/Icon"

/** A6 초대 링크 공유: 첫 대화를 올리기 전에 단톡방에 먼저 알린다(사전 고지 겸 초대). 정리 담당이 복사한 때부터 6시간 뒤 올릴 수 있다 */
export default function Notice() {
  const team = useTeam()
  const { t } = useParams<{ t: string }>()
  const [done, setDone] = useState(false)
  const [copied, setCopied] = useState(false) // R81: 복사와 "올렸어요"를 나눈다(붙여 넣기 전에 6시간이 시작되지 않게)
  const router = useRouter()
  const [err, setErr] = useState<string | null>(null)
  const [manual, setManual] = useState(false) // 클립보드가 막힌 기기: 길게 눌러 직접 복사한 뒤 알린 것으로 남긴다
  // 링크를 새로 만들었을 수 있어 팀 정보를 다시 받는다(팀 머리의 저장본은 옛 링크일 수 있음)
  // undefined: 받는 중, null: 링크 없음(팀원), "": 받지 못함. 지금 링크를 받은 뒤에만 복사한다(옛 링크를 퍼뜨리지 않게)
  const [invite, setInvite] = useState<string | null | undefined>(undefined)
  const fetchInvite = useCallback(() => api<Team[]>("/teams").then(ts => setInvite(ts.find(x => String(x.id) === t)?.invite ?? null)).catch(() => setInvite("")), [t])
  useEffect(() => { fetchInvite() }, [fetchInvite])
  const load = () => { setInvite(undefined); fetchInvite() }
  const token = invite
  const link = typeof window !== "undefined" && token ? `${window.location.origin}/join/${token}` : ""
  const msg = `[팀로그] 이 대화를 해외 AI로 정리해요. 승인된 팀원만 보고, 빼기는 가입 없이 돼요. 원문은 팀이 끝난 다음 날부터 30일 뒤에 지워요. 6시간 뒤부터 대화를 올려요. 들어오거나 내 메시지를 빼려면 아래 초대 링크를 눌러 주세요.\n${link}`

  const org = team?.role === "ORGANIZER"
  async function copy() {
    setErr(null)
    if (!manual) try { await navigator.clipboard.writeText(msg) } catch { setManual(true); setErr("복사하지 못했어요. 메시지를 길게 눌러 복사한 뒤 아래 버튼을 눌러 주세요"); return }
    setCopied(true)
    requestAnimationFrame(() => document.getElementById("posted")?.focus()) // R114: 사라진 복사 버튼 대신 다음 할 일로
  }
  const refreshTeam = useContext(TeamRefresh)
  const posting = useRef(false)
  async function posted() {
    if (posting.current || done) return; posting.current = true // R118: 두 번 눌러 두 번 보내지 않게
    setErr(null)
    try {
      if (org) { await api(`/teams/${t}/noticed`, { method: "POST" }); refreshTeam() } // R91: 장부의 "먼저 알리고" 안내가 낡지 않게
      setDone(true); router.push(`/teams/${t}`)
    } catch (x) { setErr((x as Error).message); posting.current = false }
  }

  return (
    <main id="main" className="body">
      <Link className="back" href={`/teams/${t}`}><Icon n="back" />닫기</Link>
      <h1 className="mt">대화를 올리기 전에<br />단톡방에 먼저 알려 주세요</h1>
      <h2>단톡방에 올릴 메시지</h2>
      <div className="quote" style={{ whiteSpace: "pre-wrap" }}>{msg}</div>
      <ol className="steps">
        <li>메시지를 복사해요</li>
        <li>단톡방에 붙여 넣어요</li>
        <li>말풍선을 길게 눌러 공지로 올려요</li>
      </ol>
      {err && <p className="err" role="alert">{err}</p>}
      <div role="status">{copied && !done && <p className="sub">{org ? "복사했어요. 단톡방에 붙여 넣고 아래 버튼을 눌러 주세요. 그때부터 6시간 뒤에 대화를 올릴 수 있어요" : "복사했어요. 대화 올리기는 정리 담당이 단톡방에 알린 뒤부터 돼요"}</p>}</div>
      {invite === null && <p className="sub">초대 링크는 정리 담당만 볼 수 있어요. 단톡방 알림은 정리 담당에게 부탁해 주세요</p>}
      {invite === "" && <p className="err" role="alert">초대 링크를 받지 못했어요. <button className="btn sm" onClick={load}>다시 불러오기</button></p>}
      <div className="foot">
        {copied || manual
          ? <>{!manual && <button className="btn" onClick={copy}><Icon n="copy" />다시 복사</button>}
              <button id="posted" className="btn primary" onClick={posted} disabled={done}>{org ? "단톡방에 올렸어요" : "다 했어요"}</button></>
          : <button className="btn primary" onClick={copy} disabled={!team || !token}><Icon n="copy" />메시지 복사</button>}
      </div>
    </main>
  )
}
