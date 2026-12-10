"use client"
import { useEffect } from "react"
import { useRouter } from "next/navigation"
import { api, ApiError, safePath, type Team } from "@/lib/api"

/** 처음 들어오면: 로그인 안 했으면 로그인, 팀이 하나면 그 팀, 아니면 시작 화면 */
export default function Home() {
  const router = useRouter()
  useEffect(() => {
    const back = safePath(sessionStorage.getItem("next")) // 카카오 로그인 뒤 원래 가려던 곳
    sessionStorage.removeItem("next")
    if (back !== "/") { router.replace(back); return }
    api<Team[]>("/teams")
      .then(ts => router.replace(ts.length === 1 ? `/teams/${ts[0].id}` : "/start"))
      .catch(e => router.replace(e instanceof ApiError && e.status === 401 ? "/login" : "/start"))
  }, [router])
  return <div className="body plain"><div className="skel" style={{ marginTop: 80 }} /></div>
}
