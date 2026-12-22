import type { Metadata, Viewport } from "next"
import "./globals.css"
import { ServiceWorker } from "@/components/ServiceWorker"
import { TitleSync } from "@/components/TitleSync"

export const metadata: Metadata = { title: "팀로그", description: "단톡·회의에서 바뀐 결정과 할 일을 한곳에", appleWebApp: { capable: true, title: "팀로그", statusBarStyle: "default" } } // R144: iOS 홈 화면(아이콘 파일은 아직 없음)
export const viewport: Viewport = { width: "device-width", initialScale: 1, themeColor: "#f8f5f2" }

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="ko">
      <body><a className="skip" href="#main">본문으로 건너뛰기</a><div className="app">{children}</div><ServiceWorker /><TitleSync /></body>
    </html>
  )
}
