"use client"
import { useEffect } from "react"

/** 프로덕션에서만 서비스 워커 등록(개발 서버의 HMR과 섞이지 않게) */
export function ServiceWorker() {
  useEffect(() => {
    if (process.env.NODE_ENV === "production" && "serviceWorker" in navigator) navigator.serviceWorker.register("/sw.js").catch(() => {})
  }, [])
  return null
}
