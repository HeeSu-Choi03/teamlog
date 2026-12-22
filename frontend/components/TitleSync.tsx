"use client"
import { useEffect } from "react"

/** R114: 화면마다 탭 제목을 그 화면의 h1으로(모든 화면이 클라이언트라 metadata를 못 쓴다) */
export function TitleSync() {
  useEffect(() => {
    const sync = () => { const h = (document.querySelector("main h1") as HTMLElement | null)?.innerText?.replace(/\s+/g, " ").trim(); /* 줄바꿈(br)도 띄어 읽게 */ const t = h ? `${h} | 팀로그` : "팀로그"; if (document.title !== t) document.title = t }
    const o = new MutationObserver(sync) // ponytail: 화면 전체를 지켜본다, 느려지면 경로 바뀔 때만
    o.observe(document.body, { childList: true, subtree: true, characterData: true })
    sync()
    return () => o.disconnect()
  }, [])
  return null
}
