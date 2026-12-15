"use client"
import { useEffect } from "react"
import { usePathname } from "next/navigation"

/**
 * 프로덕션에서만 서비스 워커 등록(개발 서버의 HMR과 섞이지 않게).
 * 화면을 옮길 때마다 그 경로 HTML과 불러온 정적 파일을 워커에 알려 저장하게 한다(앱 안 이동은 문서를 새로 받지 않으니)
 * ponytail: 경로마다 HTML을 한 번 더 받는다. 화면이 많아지면 방문한 경로만 표시해 두고 끊길 때만 쓰는 쪽으로
 */
export function ServiceWorker() {
  const path = usePathname()
  useEffect(() => {
    if (process.env.NODE_ENV !== "production" || !("serviceWorker" in navigator)) return
    navigator.serviceWorker.register("/sw.js").then(() => navigator.serviceWorker.ready).then(reg => {
      const assets = performance.getEntriesByType("resource").map(x => x.name).filter(n => new URL(n).pathname.startsWith("/_next/static/"))
      reg.active?.postMessage({ cache: [path, ...assets] })
    }).catch(() => {})
  }, [path])
  return null
}
