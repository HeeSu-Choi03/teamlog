"use client"
import Link from "next/link"
import { usePathname } from "next/navigation"
import { useMedia } from "@/lib/api"

const MENU = [["/me", "내 계정"], ["/me/notifications", "알림"], ["/me/opt-out", "내 메시지 빼기"], ["/me/withdraw", "탈퇴"]]

/** W9: 넓은 화면은 왼쪽 계정 메뉴 + 오른쪽 내용. 모바일은 화면마다 그대로 */
export default function MeLayout({ children }: { children: React.ReactNode }) {
  const wide = useMedia("(min-width:1024px)")
  const path = usePathname()
  // CR#92: 폭이 바뀌어도 children 자리를 그대로 둬서 화면 상태(고른 팀 등)가 초기화되지 않게
  return (
    <div className={wide ? "mewrap" : undefined} style={wide ? undefined : { display: "contents" }}>
      {wide && <nav className="subnav" aria-label="내 계정">
        <Link className="brand" href="/">팀<span>로그</span></Link>
        {MENU.map(([h, l]) => <Link key={h} href={h} aria-current={path === h ? "page" : undefined}>{l}</Link>)}
      </nav>}
      {children}
    </div>
  )
}
