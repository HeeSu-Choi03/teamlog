import type { Metadata, Viewport } from "next"
import "./globals.css"
import { ServiceWorker } from "@/components/ServiceWorker"

export const metadata: Metadata = { title: "팀로그", description: "단톡·회의에서 바뀐 결정과 할 일을 한곳에" }
export const viewport: Viewport = { width: "device-width", initialScale: 1, themeColor: "#f8f5f2" }

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="ko">
      <body><div className="app">{children}</div><ServiceWorker /></body>
    </html>
  )
}
