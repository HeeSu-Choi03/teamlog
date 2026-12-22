"use client"
import { useEffect, useState } from "react"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { api, forgetLedger, safePath, type Team } from "@/lib/api"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

/** 처음 들어오면: 로그인했으면 팀(하나면 그 팀, 아니면 시작 화면), 안 했으면 A1 첫 화면 */
export default function Home() {
  const router = useRouter()
  const [guest, setGuest] = useState(false)
  const [down, setDown] = useState(false) // 서버 오류: 로그인한 사람에게 첫 화면을 보여 로그아웃된 줄 알게 하지 않는다
  useEffect(() => {
    const back = safePath(sessionStorage.getItem("next")) // 카카오 로그인 뒤 원래 가려던 곳
    sessionStorage.removeItem("next")
    if (back !== "/") { router.replace(back); return }
    // api()는 401이면 로그인으로 보내 버리니, 로그인했는지는 먼저 직접 본다
    fetch("/api/auth/me").then(r => {
      if (r.status >= 500) { setDown(true); return }
      if (!r.ok) { forgetLedger(); setGuest(true); return } // 로그인 안 함. R118: 다른 탭에서 로그아웃했으면 이 탭의 옛 저장본도 지운다
      api<Team[]>("/teams").then(ts => router.replace(ts.length === 1 ? `/teams/${ts[0].id}` : "/start")).catch(() => router.replace("/start"))
    }).catch(() => setDown(true)) // R103: 연결이 끊긴 것을 로그아웃으로 보이지 않게
  }, [router])
  if (down) return <main id="main" className="body plain" style={{ paddingTop: 56 }}><h1>팀로그</h1><LoadError /></main>
  if (!guest) return <main id="main" className="body plain landing"><div className="skel" style={{ marginTop: 80 }} /></main>
  return <Landing />
}

function Landing() {
  const router = useRouter()
  const [link, setLink] = useState<string | null>(null)
  const [bad, setBad] = useState(false)
  // 받은 초대 링크를 붙여 넣으면 그 팀 참여 화면으로(이 사이트의 /join/… 경로만)
  function open(e: React.FormEvent) {
    e.preventDefault()
    try {
      const u = new URL(link!.trim(), window.location.origin)
      if (u.origin === window.location.origin && /^\/join\/[0-9a-f]{32}\/?$/.test(u.pathname)) { router.push(u.pathname + u.search); return }
    } catch {}
    setBad(true)
  }
  return (
    <main id="main" className="body plain landing">
      <header className="land-head">
        <div className="brand">팀<span>로그</span></div>
        <nav className="land-nav" aria-label="시작">
          <Link className="link" href="/login">로그인</Link>
          <a className="btn sm kakao" href="/api/auth/kakao" onClick={() => sessionStorage.removeItem("next")}><Icon n="chat" />카카오로 시작하기</a>
        </nav>
      </header>
      <section className="land-hero">
      <div className="land-copy">
        <h1 className="hero">단톡에서 바뀐 결정,<br />지금 유효한 것만 남겨요</h1>
        <p className="sub">카톡 대화를 올리면 바뀐 결정과 어긋난 말을 짚어 줘요</p>
      </div>

      <figure className="mt2 land-ex" style={{ margin: 0 }}>
      <figcaption className="sr-only">예시 화면</figcaption>
      <div className="list mt2">
        <div className="row">
          <div className="topic"><span>최종 발표일</span><span className="tag ok"><Icon n="check" />민재 확인</span></div>
          <div className="now">12월 17일(목) 15시</div>
          <div className="was"><span className="tag prev">이전</span>12월 18일(금)</div>
        </div>
      </div>
      <div className="warn mt">
        <div className="topic">결정과 어긋난 말</div>
        <p style={{ marginTop: 4 }}>&ldquo;금요일 발표니까 목요일 밤까지 PPT 끝내자&rdquo;</p>
        <p>확인된 결정은 <b>17일(목)</b>이에요</p>
      </div>
      <p className="help" aria-hidden="true">예시 화면이에요</p>
      </figure>

      <div className="foot col land-acts">
        <a className="btn block kakao" href="/api/auth/kakao" onClick={() => sessionStorage.removeItem("next")}><Icon n="chat" />카카오로 시작하기</a>
        <Link className="btn block" href="/login">메일로 시작하기</Link>
        {link === null
          ? <button className="btn ghost block" onClick={() => setLink("")}>초대 링크를 받았어요</button>
          : <form onSubmit={open} className="field" style={{ marginTop: 0 }}>
              <label htmlFor="link">받은 초대 링크</label>
              <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
                <input id="link" style={{ flex: "1 1 200px" }} className="input" autoFocus inputMode="url" value={link} onChange={e => { setLink(e.target.value); setBad(false) }} placeholder="초대 링크 붙여 넣기" />
                <button className="btn primary" style={{ flex: "none" }} disabled={!link.trim()}>열기</button>
                <button type="button" className="btn ghost" style={{ flex: "none" }} onClick={() => { setLink(null); setBad(false) }}>닫기</button>
              </div>
              {bad && <p className="err" role="alert">팀로그 초대 링크가 아니에요. 받은 링크를 그대로 붙여 넣어 주세요</p>}
            </form>}
      </div>
      </section>

      <section className="land-more" aria-labelledby="how">
        <h2 id="how" className="sr-only">쓰는 법</h2>
        <ol role="list">
          {/* R94·R99: 실제 순서대로(알린 뒤 6시간이 지나야 단톡 대화를 올릴 수 있다) */}
          <li><b>팀 만들고 단톡방에 알리기</b><span>초대 링크가 담긴 안내를 단톡 공지에 올려요. 팀원은 승인받은 뒤 결정과 내 할 일을 봐요</span></li>
          <li><b>6시간 뒤 대화 올리기</b><span>카톡 대화방 메뉴에서 대화를 내보내 팀로그에 올려요</span></li>
          <li><b>결정 장부 받기</b><span>정리가 끝나면 결정, 바뀐 과정, 할 일이 나와요</span></li>
        </ol>
      </section>
      <section className="land-more" aria-labelledby="know">
        <h2 id="know" className="sr-only">알아 둘 것</h2>
        <ul role="list">
          <li><b>팀 안에서는 승인된 팀원만 봐요</b><span>누구나 내 메시지를 뺄 수 있어요. 정리는 해외 AI로 해요(국외 이전)</span></li>
          <li><b>원문은 팀이 끝난 다음 날부터 30일 뒤 지워요</b><span>결정과 할 일은 팀이 끝나고 1년 뒤 지워요</span></li>
          <li><b>열람·삭제는 가입 없이도</b><span><Link className="link" href="/request">요청하기</Link></span></li>
        </ul>
      </section>
    </main>
  )
}
