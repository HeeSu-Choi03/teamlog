"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { addYears, api, ApiError, day, kstToday, type Team } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

/** A4 시작 방법 + A5 팀 만들기 + A4b 초대 링크 붙여넣기 + B11 팀 전환 */
export default function Start() {
  const router = useRouter()
  const [teams, setTeams] = useState<Team[] | null>(null)
  const [waiting, setWaiting] = useState<string[]>([]) // R163: 승인을 기다리는 팀
  const [mode, setMode0] = useState<"pick" | "new" | "link">("pick")
  const setMode = (m: "pick" | "new" | "link") => { setErr(null); setMode0(m); requestAnimationFrame(() => document.querySelector<HTMLElement>("main h1")?.focus()) } // 다른 모드의 오류가 남지 않게, R88: 눌렀던 버튼이 사라지면 새 제목으로 포커스
  const [listErr, setListErr] = useState<string | null>(null) // 팀 목록 오류는 폼 오류와 따로
  const [name, setName] = useState(""); const [me, setMe] = useState(""); const [ends, setEnds] = useState("")
  const [today] = useState(kstToday) // R100: 렌더마다 시계를 읽지 않게 한 번만
  const [link, setLink] = useState("")
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const [notice, setNotice] = useState<string | null>(null)
  useEffect(() => {
    const q = new URLSearchParams(window.location.search)
    if (q.get("new") || q.get("link")) Promise.resolve().then(() => setMode(q.get("new") ? "new" : "link")) // B11 시트에서 바로
    const r = q.get("slack") ?? q.get("discord")
    if (r === "fail" || r === "cancel") Promise.resolve().then(() => setNotice(r === "fail" ? "연결하지 못했어요. 팀 탭에서 다시 해 주세요" : "연결을 취소했어요"))
    else if (q.get("gone")) Promise.resolve().then(() => setNotice("그 팀에는 더 들어갈 수 없어요. 팀이 지워졌거나, 나갔거나 내보내졌을 수 있어요. 다시 들어가려면 초대 링크로 요청해 주세요"))
    api<string[]>("/teams/waiting").then(setWaiting).catch(() => {})
    api<Team[]>("/teams").then(setTeams).catch(e => { if (!(e instanceof ApiError && e.status === 401)) setListErr(e.message) })
  }, [router])

  async function create(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setErr(null)
    try { const r = await api<{ id: number }>("/teams", { body: { name, creatorName: me, endsOn: ends } }); router.push(`/teams/${r.id}/notice`) } // A6: 올리기 전에 단톡방에 먼저 알린다
    catch (x) { setErr((x as Error).message); setBusy(false) } // R91: 이동하는 동안은 버튼을 다시 열지 않는다(팀이 두 개 생기지 않게)
  }
  function go(e: React.FormEvent) {
    e.preventDefault()
    const m = link.match(/join\/([0-9a-f]{32})/)
    if (!m) { setErr("초대 링크를 그대로 붙여 넣어 주세요"); return }
    router.push(`/join/${m[1]}`)
  }

  return (
    <main id="main" className="body plain" style={{ paddingTop: 24 }}>
      <p role="status" className="sr-only">{notice}</p>
      {notice && <div className="info">{notice}</div>}
      {mode === "pick" && <>
        <h1 tabIndex={-1} style={{ outline: "none" }}>{teams && teams.length ? "어느 팀으로 갈까요?" : "팀로그를 시작해요"}</h1>
        {waiting.length > 0 && <div className="info mt">{waiting.join(", ")}에서 승인을 기다리고 있어요. 정리 담당이 승인하면 여기에 보여요</div>}
        {teams === null ? (listErr ? <LoadError msg={listErr} /> : <div className="skel" />) : teams.length > 0 && (
          <div className="list mt">
            {teams.map(t => (
              <Link key={t.id} className="row" href={`/teams/${t.id}`} style={{ display: "flex", justifyContent: "space-between", alignItems: "center", minHeight: 56 }}>
                <span style={{ minWidth: 0, overflowWrap: "anywhere" }}><b>{t.name}</b><span className="sub" style={{ display: "block" }}>{t.role === "ORGANIZER" ? "정리 담당" : "팀원"}, {t.deletionAt ? "삭제를 예약한 팀" : t.ended ? "끝난 팀" : `${day(t.endsOn)}까지`}</span>{/* R163: 끝난 팀을 쓰는 팀처럼 보이지 않게 */}</span>
                <Icon n="chev" />
              </Link>
            ))}
          </div>
        )}
        <button className="btn primary block mt2" onClick={() => setMode("new")}>새 팀 만들기</button>
        <button className="btn block mt" onClick={() => setMode("link")}>받은 초대 링크로 들어가기</button>
      </>}

      {mode === "new" && <form onSubmit={create}>
        <button type="button" className="back" disabled={busy} onClick={() => setMode("pick")}><Icon n="back" />돌아가기</button>
        {teams?.length === 0 && <ol className="stage" aria-label="시작하는 순서">
          <li aria-current="step"><span>1</span>팀 만들기</li><li><span>2</span>단톡방에 알리기</li><li><span>3</span>6시간 뒤 대화 올리기</li>
        </ol>}
        <h1 tabIndex={-1} style={{ outline: "none" }}>팀 만들기</h1>
        <div className="field"><label htmlFor="n">팀 이름</label><input id="n" className="input" required maxLength={50} value={name} onChange={e => setName(e.target.value)} placeholder="도시재생 캡스톤 3조" /></div>
        <div className="field"><label htmlFor="m">대화 속 내 이름</label><input id="m" className="input" autoComplete="name" required maxLength={30} value={me} onChange={e => setMe(e.target.value)} placeholder="예: 민재" />
          <p className="help">단톡방에 보이는 이름 그대로 적어 주세요. 내 말을 찾는 데 써요</p></div>
        <div className="field"><label htmlFor="e">팀이 끝나는 날</label><input id="e" className="input" type="date" required min={today} max={addYears(today, 1)} value={ends} onChange={e => setEnds(e.target.value)} /></div>
        {/* A5: 서버(RetentionService)와 같은 규칙. 날짜는 만든 뒤 팀 데이터 화면에서 서버가 계산해 보여 준다 */}
        <h2>지우는 때</h2>
        <dl className="list kv">
          <div className="row"><dt>원문·인용문</dt><dd>끝난 다음 날부터 30일 뒤</dd></div>
          <div className="row"><dt>결정·할 일·팀</dt><dd>끝난 날부터 1년 뒤</dd></div>
        </dl>
        {err && <p className="err" role="alert">{err}</p>}
        <button className="btn primary block mt2" disabled={busy}>만들기</button>
      </form>}

      {mode === "link" && <form onSubmit={go}>
        <button type="button" className="back" disabled={busy} onClick={() => setMode("pick")}><Icon n="back" />돌아가기</button>
        <h1 tabIndex={-1} style={{ outline: "none" }}>초대 링크 붙여넣기</h1>
        <div className="field"><label htmlFor="l">받은 초대 링크</label><input id="l" className="input" required value={link} onChange={e => setLink(e.target.value)} /></div>
        {err && <p className="err" role="alert">{err}</p>}
        <button className="btn primary block mt2">들어가기</button>
      </form>}
    </main>
  )
}
