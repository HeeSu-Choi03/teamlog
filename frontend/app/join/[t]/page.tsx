"use client"
import { useCallback, useEffect, useState } from "react"
import Link from "next/link"
import { useParams, useRouter } from "next/navigation"
import { api, ApiError, forgetLedger, jo } from "@/lib/api"

type Preview = { state: "OPEN" | "ENDED" | "CHANGED" | "NONE"; name?: string; organizer?: string | null }
type Mine = { status: "PENDING" | "APPROVED" | "REJECTED" | "REMOVED" | "LEFT" | null; writtenName: string | null; requestedAt: string | null; retryAt?: string | null; teamId: number | null }

const when = (s: string) => new Date(s).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "long", day: "numeric", weekday: "short", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })

/** 참여 링크: A8 로그인 전 미리 보기, A9 내 이름 적기, A11 승인 기다리는 중, A12 들어갈 수 없어요, A12b 링크가 바뀌었어요 */
export default function Join() {
  const { t: token } = useParams<{ t: string }>()
  const router = useRouter()
  const [pre, setPre] = useState<Preview | null>(null)
  const [mine, setMine] = useState<Mine | null | "guest">(null) // guest: 로그인 전
  const [again, setAgain] = useState(false) // 거절·내보내진 뒤 다시 요청하기
  const [name, setName] = useState("")
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const [canceled, setCanceled] = useState(false) // R94: 취소 뒤 한 시간은 다시 요청할 수 없다고 먼저 알린다
  const [loadErr, setLoadErr] = useState(false)

  const load = useCallback(async (quiet = false) => {
    if (!quiet) setLoadErr(false)
    try {
      const p = await api<Preview>(`/invites/${token}`)
      setPre(p)
      if (p.state === "CHANGED") {
        // R153: 기다리던 사람은 옛 링크로도 요청을 보고 취소할 수 있다(서버가 바로 전 링크를 받는다)
        if ((await fetch("/api/auth/me", { credentials: "same-origin" })).status === 401) return
        const m = await api<Mine>(`/invites/${token}/me`).catch(() => null)
        if (m?.teamId) { router.replace(`/teams/${m.teamId}`); return }
        if (m?.status === "PENDING") { setPre({ state: "OPEN" }); setMine(m) }
        return
      }
      if (p.state !== "OPEN" && p.state !== "ENDED") return
      // 로그인했는지는 리다이렉트 없이 본다(로그인 전이면 A8)
      const me = await fetch("/api/auth/me", { credentials: "same-origin" })
      if (me.status === 401) { setMine("guest"); return }
      const m = await api<Mine>(`/invites/${token}/me`)
      if (m.teamId) { router.replace(`/teams/${m.teamId}`); return }
      setMine(m)
    } catch { if (!quiet) setLoadErr(true) }
  }, [token, router])
  useEffect(() => { Promise.resolve().then(() => load()) }, [load])
  // R81: 승인을 기다리는 동안 30초마다 다시 본다(승인되면 팀 화면으로). 화면을 안 볼 때는 쉰다
  const waiting = typeof mine === "object" && mine?.status === "PENDING" && pre?.state === "OPEN" // R91: 링크가 바뀌면 더 묻지 않는다
  useEffect(() => {
    if (!waiting) return
    const id = setInterval(() => { if (document.visibilityState === "visible") load(true) }, 30000)
    return () => clearInterval(id)
  }, [waiting, load])

  async function send(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setErr(null); setCanceled(false)
    try { await api(`/invites/${token}/join`, { body: { writtenName: name } }); setAgain(false); await load() }
    catch (x) { if (!(x instanceof ApiError && x.status === 401)) setErr((x as Error).message) } finally { setBusy(false) }
  }
  async function cancel() {
    if (!confirm("승인 요청을 취소할까요?")) return
    setBusy(true); setErr(null)
    try { await api(`/invites/${token}/cancel`, { method: "POST" }); await load(); setCanceled(true) } catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }
  const close = () => router.replace("/")
  const next = encodeURIComponent(`/join/${token}`)

  if (loadErr) return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>팀 정보를 못 불러왔어요</h1>
      <button className="btn block mt2" onClick={() => load()}>다시 불러오기</button>
    </main>
  )
  if (!pre || mine === null && (pre.state === "OPEN" || pre.state === "ENDED")) return <main id="main" className="body plain" style={{ paddingTop: 56 }}><div className="skel" /><div className="skel" /></main>

  // A12b·없는 링크
  if (pre.state === "CHANGED" || pre.state === "NONE") return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>이 초대 링크는 더 쓸 수 없어요</h1>
      <p className="sub">{pre.state === "CHANGED" ? "정리 담당이 초대 링크를 새로 만들었어요" : "초대 링크가 맞는지 확인해 주세요"}</p>
      {pre.state === "CHANGED" && <p className="mt">단톡 공지의 새 초대 링크로 다시 들어와 주세요</p>}
      <div className="foot"><button className="btn primary" onClick={close}>닫기</button></div>
    </main>
  )

  const team = pre.name ?? ""
  if (pre.state === "ENDED" && !(mine !== "guest" && mine?.status === "PENDING")) return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>들어갈 수 없어요</h1>
      <p className="sub">{team}{jo(team, "은", "는")} 끝났거나 삭제가 예약된 팀이에요</p>
      <div className="foot"><button className="btn primary" onClick={close}>닫기</button></div>
    </main>
  )

  // A8 로그인 전: 팀 이름과 정리 담당 이름만
  if (mine === "guest") return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>{team}<br />팀로그에 들어가기</h1>
      {pre.organizer && <p className="sub">{pre.organizer}님이 단톡 대화로 결정과 할 일을 정리해 두었어요</p>}
      <h2>들어가는 순서</h2>
      <ol className="steps"><li>카카오로 로그인</li><li>대화 속 내 이름 적기</li><li>정리 담당이 승인하면 열려요</li></ol>
      <h2>알아 둘 것</h2>
      <dl className="list kv">
        <div className="stat"><dt>볼 수 있는 사람</dt><dd>승인된 팀원만</dd></div>
        <div className="stat"><dt>정리하는 곳</dt><dd>해외 AI(국외 이전)</dd></div>
        <div className="stat"><dt>내 메시지</dt><dd>언제든 뺄 수 있어요</dd></div>
      </dl>
      <p className="help">카톡에서 로그인이 풀리면 다른 브라우저로 열어 주세요</p>
      <div className="foot col">
        <a className="btn primary kakao" href={`/api/auth/kakao?next=${encodeURIComponent(`/join/${token}`)}`} onClick={() => { forgetLedger(); sessionStorage.setItem("next", `/join/${token}`) }}>카카오로 시작하기</a>
        <div style={{ display: "flex", flexWrap: "wrap", justifyContent: "space-between", gap: 8 }}>
          <Link className="btn ghost" href={`/login?next=${next}`}>메일로 시작하기</Link>
          <Link className="btn ghost" href="/request">가입 없이 열람·삭제 요청</Link>
        </div>
      </div>
    </main>
  )

  const m = mine!
  // A11 승인 기다리는 중
  if (m.status === "PENDING") return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>승인 요청을 보냈어요</h1>
      <p className="sub">{pre.state === "ENDED" ? "이 팀은 끝났거나 곧 지워져서 새로 승인할 수 없어요. 요청을 취소해 주세요" : "정리 담당이 승인하면 이 화면이 팀으로 넘어가요"}</p>
      <dl className="list kv mt">
        <div className="stat"><dt>팀</dt><dd>{team}</dd></div>
        <div className="stat"><dt>대화 속 이름</dt><dd>{m.writtenName}</dd></div>
        {m.requestedAt && <div className="stat"><dt>보낸 시각</dt><dd>{when(m.requestedAt)}</dd></div>}
      </dl>
      <p className="help">창을 닫았으면 초대 링크를 다시 누르면 결과가 보여요</p>
      {err && <p className="err" role="alert">{err}</p>}
      <div className="foot">
        <button className="btn" onClick={cancel} disabled={busy}>요청 취소</button>
        <Link className="btn primary" href="/me/notifications">알림 켜기</Link>
      </div>
    </main>
  )

  // A12 거절·내보내짐: 다시 요청하면 승인을 다시 받는다
  if ((m.status === "REJECTED" || m.status === "REMOVED") && !again) return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>{m.status === "REJECTED" ? "승인 요청이 거절됐어요" : "팀에서 내보내졌어요"}</h1>
      <p className="sub">{team}{m.writtenName ? `, 대화 속 이름 "${m.writtenName}"` : ""}</p>
      <p className="mt">{m.status === "REJECTED" ? "정리 담당이 단톡의 그 사람과 다르다고 봤어요. 다시 요청은 하루 뒤부터 할 수 있어요" : "다시 요청은 하루 뒤부터 할 수 있고, 정리 담당이 승인해야 들어갈 수 있어요"}</p>
      <div className="foot">
        <button className="btn" onClick={close}>닫기</button>
        {m.retryAt && <p className="sub">{when(m.retryAt)}부터 다시 요청할 수 있어요</p>}
        <button className="btn primary" disabled={!!m.retryAt} onClick={() => { setName(m.writtenName ?? ""); setAgain(true) }}>다시 요청하기</button>
      </div>
    </main>
  )

  // A9 내 이름 적기(처음, 나갔다 다시, 다시 요청)
  return (
    <main id="main" className="body plain" style={{ paddingTop: 56 }}>
      <h1>대화 속 내 이름을 적어 주세요</h1>
      <p className="sub">{team ? `${team}에 들어가기를 요청해요. ` : ""}단톡방에 보이는 이름 그대로 적어요</p>
      <form onSubmit={send}>
        <div className="field"><label htmlFor="w">대화 속 내 이름</label>
          <input id="w" className="input" required maxLength={30} value={name} onChange={e => setName(e.target.value)} autoComplete="nickname" placeholder="예: 김민재" />
          <p className="help">다른 팀원 이름은 승인 뒤에 보여요</p></div>
        {canceled && <p className="sub" role="status">요청을 취소했어요. 다시 요청은 한 시간 뒤에 할 수 있어요</p>}
        {!canceled && m.retryAt && <p className="sub">{when(m.retryAt)}부터 다시 요청할 수 있어요</p>}
        {err && <p className="err" role="alert">{err}</p>}
        <button className="btn primary block mt2" disabled={busy || !name.trim() || (!!m.retryAt && !canceled)}>{busy ? "보내는 중" : "승인 요청 보내기"}</button>
      </form>
    </main>
  )
}
