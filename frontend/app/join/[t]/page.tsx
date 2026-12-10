"use client"
import { useState } from "react"
import { useParams, useRouter } from "next/navigation"
import { api, ApiError } from "@/lib/api"

/** A8 팀원 링크 진입 + A9 내 이름 적기 + A11 승인 기다리는 중 */
export default function Join() {
  const { t } = useParams<{ t: string }>()
  const router = useRouter()
  const [name, setName] = useState("")
  const [done, setDone] = useState(false)
  const [err, setErr] = useState<string | null>(null)

  async function send(e: React.FormEvent) {
    e.preventDefault(); setErr(null)
    try { await api(`/teams/${t}/join`, { body: { writtenName: name } }); setDone(true) }
    catch (x) { if (x instanceof ApiError && x.status === 401) router.push("/login"); else setErr((x as Error).message) }
  }

  if (done) return (
    <main className="body plain" style={{ paddingTop: 56 }}>
      <h1>승인을 기다리는 중이에요</h1>
      <p className="sub">정리 담당이 확인하면 팀 장부를 볼 수 있어요</p>
      <button className="btn block mt2" onClick={() => router.push("/")}>새로고침</button>
    </main>
  )
  return (
    <main className="body plain" style={{ paddingTop: 56 }}>
      <h1>팀에 들어가기</h1>
      <form onSubmit={send}>
        <div className="field"><label htmlFor="w">단톡방에서 내 이름</label>
          <input id="w" className="input" required maxLength={30} value={name} onChange={e => setName(e.target.value)} />
          <p className="help">정리 담당이 이 이름으로 누구인지 확인해요</p></div>
        {err && <p className="err" role="alert">{err}</p>}
        <button className="btn primary block mt2">승인 요청</button>
      </form>
    </main>
  )
}
