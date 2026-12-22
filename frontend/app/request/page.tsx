"use client"
import { useState } from "react"
import Link from "next/link"
import { api, arrowKeys } from "@/lib/api"

/** P7 가입 없이 삭제·열람 요청 */
export default function Request() {
  const [f, setF] = useState({ kind: "DELETE", name: "", contact: "", teamHint: "", chatName: "", detail: "" })
  const [due, setDue] = useState<string | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const set = (k: keyof typeof f) => (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => setF({ ...f, [k]: e.target.value })

  async function send(e: React.FormEvent) {
    e.preventDefault(); if (busy) return; setErr(null); setBusy(true)
    try { setDue((await api<{ dueOn: string }>("/data-requests", { body: f })).dueOn) } catch (x) { setErr((x as Error).message) } finally { setBusy(false) }
  }
  if (due) return <main id="main" className="body plain" style={{ paddingTop: 56 }}><h1>요청을 받았어요</h1><p className="sub">{Number(due.slice(5, 7))}월 {Number(due.slice(8, 10))}일까지 적어 주신 메일로 답을 드려요</p><Link className="btn mt" href="/">처음으로</Link></main>
  return (
    <main id="main" className="body plain" style={{ paddingTop: 32 }}>
      <h1>내 정보 열람·삭제 요청</h1>
      <p className="sub">팀로그를 쓰지 않아도 요청할 수 있어요. 10일 안에 메일로 답해요</p>
      <form onSubmit={send}>
        <div className="mt" role="radiogroup" aria-label="요청 종류" onKeyDown={arrowKeys}>
          {([["DELETE", "내 메시지를 지워 주세요"], ["ACCESS", "저장된 내 정보를 보여 주세요"]] as const).map(([k, l]) =>
            <button type="button" key={k} role="radio" aria-checked={f.kind === k} tabIndex={f.kind === k ? 0 : -1} className={`opt${f.kind === k ? " on" : ""}`} onClick={() => setF({ ...f, kind: k })}><span className="radio" />{l}</button>)}
        </div>
        <div className="field"><label htmlFor="n">이름</label><input id="n" className="input" autoComplete="name" required maxLength={50} value={f.name} onChange={set("name")} /></div>
        <div className="field"><label htmlFor="c">답을 받을 메일</label><input id="c" className="input" type="email" autoComplete="email" required value={f.contact} onChange={set("contact")} /></div>
        <div className="field"><label htmlFor="t">팀 이름이나 초대 링크</label><input id="t" className="input" maxLength={200} value={f.teamHint} onChange={set("teamHint")} /></div>
        <div className="field"><label htmlFor="cn">대화 속 내 이름</label><input id="cn" className="input" maxLength={50} value={f.chatName} onChange={set("chatName")} /></div>
        <div className="field"><label htmlFor="d">내용 (선택)</label><textarea id="d" className="input" style={{ minHeight: 96 }} maxLength={2000} value={f.detail} onChange={set("detail")} /></div>
        {err && <p className="err" role="alert">{err}</p>}
        <button className="btn primary block mt2" disabled={busy}>{busy ? "보내는 중" : "보내기"}</button>
      </form>
    </main>
  )
}
