"use client"
import { useEffect, useRef, useState } from "react"
import { useRouter } from "next/navigation"
import { api } from "@/lib/api"
import { disablePush, enablePush, pushOn, type PushPrefs } from "@/lib/push"
import { Icon } from "@/components/Icon"
import { LoadError } from "@/components/LoadError"

const KINDS: [string, string, string?][] = [
  ["RECHECK", "내 할 일을 다시 확인해야 할 때", "걸린 결정이 바뀌었을 때"],
  ["DUE_SOON", "마감 하루 전"],
  ["PROPOSED", "결정과 어긋난 말이 나왔을 때"],
  ["CONFIRMED", "결정이 확인됐을 때"],
  ["UNCONFIRMED", "결정의 확인이 풀렸을 때"],
  ["JOIN_REQUEST", "승인 요청", "승인할 수 있는 팀원에게만 와요"],
  ["JOINED", "새 팀원이 들어왔을 때"],
  ["SUMMARIZED", "정리가 끝났을 때", "내가 올린 것만"],
]

/** P2 알림 설정 + P6 이 기기에서 알림 켜기 */
export default function Notifications() {
  const router = useRouter()
  const [p, setP] = useState<PushPrefs | null>(null)
  const [on, setOn] = useState<boolean | null>(null)
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => {
    api<PushPrefs>("/notices/push").then(setP).catch(e => setErr(e.message))
    pushOn().then(setOn).catch(() => setOn(false))
  }, [])

  // 저장은 한 줄로 차례대로 보낸다(늦게 끝난 앞 요청이 뒤 조작을 덮지 않게). gen은 조작 차례:
  // 실패하면 서버 값으로 다시 맞추되, 그 응답이 오기 전에 새로 누른 것이 있으면 버린다
  const queue = useRef<Promise<unknown>>(Promise.resolve())
  const gen = useRef(0)
  const send = (path: string, body: unknown) => {
    const g = ++gen.current
    queue.current = queue.current.then(() => api(path, { method: "PUT", body })).catch((e: Error) => {
      setErr(e.message)
      return api<PushPrefs>("/notices/push").then(x => { if (gen.current === g) setP(x) }).catch(() => {})
    })
  }
  const save = (next: PushPrefs) => { setP(next); setErr(null); send("/notices/push", { off: next.off, quiet: next.quiet }) }
  const mute = (id: number, muted: boolean) => {
    setP(cur => cur && { ...cur, teams: cur.teams.map(t => t.id === id ? { ...t, muted } : t) }); setErr(null)
    send(`/notices/push/teams/${id}`, { muted })
  }
  async function device() {
    if (!p?.publicKey) return
    setBusy(true); setErr(null)
    try { if (on) await disablePush(); else await enablePush(p.publicKey); setOn(!on) } catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }

  return (
    <main id="main" className="body plain">
      <button className="back" onClick={() => window.history.length > 1 ? router.back() : router.replace("/me")}><Icon n="back" />내 계정</button>
      <h1>알림</h1>
      <p className="sub">알림마다 팀 이름이 붙어요. 팀마다 끌 수 있어요</p>
      {p === null ? (err ? <LoadError msg={err} /> : <div className="skel" aria-busy="true" />) : (
        <>
          {!p.ready ? <p className="sub mt">휴대폰 알림은 준비 중이에요. 그동안은 앱의 알림 목록에서 볼 수 있어요</p> : (
            <div className="list mt">
              <button className="check" role="switch" aria-checked={!!on} disabled={busy || on === null} onClick={device}>
                <span>이 기기에서 알림 받기<span className="sub" style={{ display: "block", margin: 0 }}>아이폰은 Safari 공유 메뉴에서 홈 화면에 추가한 뒤 그 앱에서 켜요</span></span><span className="tog" aria-hidden />
              </button>
            </div>
          )}
          <div className="list mt">
            {KINDS.map(([k, label, help]) => {
              const v = !p.off.includes(k)
              return (
                <button key={k} className="check" role="switch" aria-checked={v} onClick={() => save({ ...p, off: v ? [...p.off, k] : p.off.filter(x => x !== k) })}>
                  <span>{label}{help && <span className="sub" style={{ display: "block", margin: 0 }}>{help}</span>}</span><span className="tog" aria-hidden />
                </button>
              )
            })}
          </div>
          <div className="list mt">
            <button className="check" role="switch" aria-checked={p.quiet} onClick={() => save({ ...p, quiet: !p.quiet })}>
              <span>조용한 시간<span className="sub" style={{ display: "block", margin: 0 }}>밤 11시 ~ 아침 8시에는 보내지 않아요</span></span><span className="tog" aria-hidden />
            </button>
          </div>
          {p.teams.length > 0 && <>
            <h2>팀별로 받기</h2>
            <div className="list">
              {p.teams.map(t => (
                <button key={t.id} className="check" role="switch" aria-checked={!t.muted} onClick={() => mute(t.id, !t.muted)}>
                  <span style={{ overflowWrap: "anywhere" }}>{t.name}</span><span className="tog" aria-hidden />
                </button>
              ))}
            </div>
          </>}
          {err && <p className="err" role="alert">{err}</p>}
        </>
      )}
    </main>
  )
}
