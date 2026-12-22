"use client"
import { useEffect } from "react"

/** R114: 화면마다 탭 제목을 그 화면의 h1으로(모든 화면이 클라이언트라 metadata를 못 쓴다) */
export function TitleSync() {
  useEffect(() => {
    const sync = () => { const el = document.querySelector("main h1"); const h = el && Array.from(el.childNodes).map(n => n.nodeName === "BR" ? " " : n.textContent).join("").replace(/\s+/g, " ").trim(); /* br은 띄어 읽고, 레이아웃을 다시 계산하는 innerText는 쓰지 않는다(R179) */ const t = h ? `${h} | 팀로그` : "팀로그"; if (document.title !== t) document.title = t }
    const o = new MutationObserver(sync) // ponytail: 화면 전체를 지켜본다, 느려지면 경로 바뀔 때만
    o.observe(document.body, { childList: true, subtree: true, characterData: true })
    sync()
    return () => o.disconnect()
  }, [])
  return null
}
