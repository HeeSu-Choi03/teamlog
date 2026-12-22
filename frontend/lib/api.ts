import { useCallback, useSyncExternalStore } from "react"
// 백엔드 호출: 같은 출처(/api, next.config의 rewrites)로 보내 세션 쿠키가 따라가게 한다
export class ApiError extends Error {
  // data: 서버가 준 ProblemDetail 전체(올리기 멈춤 code·기간 같은 값)
  constructor(public status: number, message: string, public data?: Record<string, unknown>) { super(message) }
}

/** 끊겼을 때 쓰는 장부 저장본(sessionStorage "ledger:팀"): 로그아웃·탈퇴·로그인 풀림·권한 없음이면 지운다 */
let epoch = 0
export function forgetLedger() {
  epoch++ // 지우기 전에 시작한 요청이 끝나서 다시 저장하지 못하게
  if (typeof sessionStorage === "undefined") return
  Object.keys(sessionStorage).filter(k => k.startsWith("ledger:")).forEach(k => sessionStorage.removeItem(k))
  sessionStorage.removeItem("next") // R152: 로그아웃한 탭에서 다음 사람이 옛 초대 링크로 가지 않게
  // R127: 서비스 워커가 끊겼을 때 쓰려고 저장한 화면(로그인한 사람의 팀 화면)도 지운다. 공용 기기에서 다음 사람에게 보이지 않게
  if (typeof caches !== "undefined") caches.keys().then(ks => ks.forEach(k => caches.delete(k))).catch(() => {})
}

/** 장부 저장본 쓰기: 요청을 시작한 뒤 로그아웃·401로 지워졌으면 쓰지 않고, 저장 실패(용량 등)는 무시한다 */
export const ledgerEpoch = () => epoch
export function saveLedger(key: string, value: unknown, since: number) {
  if (since !== epoch) return
  try { sessionStorage.setItem(key, JSON.stringify(value)) } catch {}
}

export async function api<T = unknown>(path: string, opts: { method?: string; body?: unknown; text?: string } = {}): Promise<T> {
  const headers: Record<string, string> = {}
  let body: BodyInit | undefined
  if (opts.text !== undefined) { headers["Content-Type"] = "text/plain;charset=UTF-8"; body = opts.text }
  else if (opts.body !== undefined) { headers["Content-Type"] = "application/json"; body = JSON.stringify(opts.body) }
  const method = opts.method ?? (body ? "POST" : "GET")
  if (method === "POST" && (path === "/auth/logout" || path === "/auth/withdraw")) forgetLedger() // 탈퇴 화면의 GET 조회는 저장본을 지우지 않는다
  // 연결이 끊기면 브라우저 영어 문구(Failed to fetch) 대신
  const res = await fetch(`/api${path}`, { method, headers, body, credentials: "same-origin" })
    .catch(() => { throw new Error("인터넷 연결을 확인하고 다시 해 주세요") })
  // 로그인 풀림(401)·동의 전(428)이면 그 화면으로 보내고, 이 호출은 끝내지 않는다(뒤 코드가 오류를 그리지 않게)
  const loginFlow = path.startsWith("/auth/email") || path.startsWith("/auth/kakao")
  const to = res.status === 401 && !loginFlow ? "/login" : res.status === 428 ? "/consent" : null
  if (res.status === 401) forgetLedger()
  if (to && typeof window !== "undefined" && window.location.pathname !== to) {
    window.location.href = `${to}?next=${encodeURIComponent(window.location.pathname + window.location.search)}`
    return new Promise<T>(() => {})
  }
  if (!res.ok) {
    let msg = "서버가 요청을 처리하지 못했어요. 잠시 뒤 다시 해 주세요"
    let data: Record<string, unknown> | undefined
    if (res.status === 413) msg = "파일이 너무 커요. 나눠서 올려 주세요" // R141: 다시 해도 안 되는 오류
    try { data = await res.json(); if (typeof data?.detail === "string" && data.detail) msg = data.detail } catch {}
    throw new ApiError(res.status, msg, data)
  }
  const t = await res.text()
  try { return (t ? JSON.parse(t) : undefined) as T } catch { throw new ApiError(res.status, "서버 응답을 읽지 못했어요. 잠시 뒤 다시 해 주세요") } // R96: 프록시 오류 화면(HTML)이 200으로 올 때
}

export type Team = {
  id: number; name: string; role: string; endsOn: string; deletionAt: string | null; memberId: number
  ended: boolean; extended: boolean; rawPurgeOn: string; teamPurgeOn: string // 끝남·지우는 날은 서버가 정한다
  uploadsFrom: string | null // 단톡에 알린(A6) 뒤 대화를 올릴 수 있는 때, 알리기 전이면 null
  invite: string | null // 참여 링크 토큰(승인된 팀원 모두, 새로 만들기는 정리 담당만)
  anyoneApproves?: boolean // D4 팀원 누구나 승인
}
/** 올리기 화면의 두 가지 동의 문구 버전(서버 UPLOAD_CONSENT와 같아야 받는다) */
export const UPLOAD_CONSENT = "upload-2026-12"
export type Decision = { id: number; topic: string; value: string; status: "NEEDS_CHECK" | "AI_CONFIDENT" | "CONFIRMED"; history: string[]; historyAt?: (string | null)[]; proposed: string | null; confirmedBy?: string | null; historyBy?: (string | null)[] }
export type Quote = { author: string; at: string; body: string; recordedBy: string | null }
export type Todo = { id: number; task: string; ownerId: number | null; ownerName: string | null; due: string | null; done: boolean; recheck: boolean; ownerLeft: boolean; decisionId?: number | null }
export type Member = { id: number; role: string; chatName: string | null; writtenName: string; joinedOn?: string | null; requestedAt?: string | null }
export type Plan = { plan: string; used: number; freeLimit: number; price: number; billing: boolean }
export type IngestResult = { added: number; duplicate: number; excluded: number; skippedLines: number }

/** 2026-12-16 → 12월 16일(수) */
export function day(iso: string) {
  const [y, m, d] = iso.slice(0, 10).split("-").map(Number)
  const w = "일월화수목금토"[new Date(y, m - 1, d).getDay()]
  return `${m}월 ${d}일(${w})`
}

/** role=tablist·radiogroup 안에서 화살표·Home·End로 옮기고 고른다 */
export function arrowKeys(e: React.KeyboardEvent<HTMLElement>) {
  if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return
  const items = [...e.currentTarget.querySelectorAll<HTMLElement>('[role="tab"],[role="radio"]')]
  const i = items.indexOf(document.activeElement as HTMLElement)
  if (i < 0) return
  const n = { ArrowRight: i + 1, ArrowDown: i + 1, ArrowLeft: i - 1, ArrowUp: i - 1, Home: 0, End: items.length - 1 }[e.key]
  if (n === undefined) return
  e.preventDefault()
  const next = items[(n + items.length) % items.length]
  next.focus()
  if (next.getAttribute("role") === "radio") next.click() // 탭은 Enter·Space로 고른다(입력이 지워지지 않게)
}

/** 로그인 뒤 돌아갈 곳: 같은 사이트의 경로만, 아니면 "/" */
export function safePath(n: string | null) {
  if (!n || !n.startsWith("/")) return "/"
  try {
    const u = new URL(n, window.location.origin)
    return u.origin === window.location.origin ? u.pathname + u.search + u.hash : "/"
  } catch { return "/" }
}

/** 한국 시간 오늘(YYYY-MM-DD) */
export const kstToday = () => new Date(Date.now() + 9 * 3600e3).toISOString().slice(0, 10)
/** YYYY-MM-DD에 n일 더하기 */
export const addDays = (iso: string, n: number) => new Date(Date.parse(iso) + n * 864e5).toISOString().slice(0, 10)
/** CR#93: 서버 LocalDate.plusYears와 같게(2월 29일 → 2월 28일) */
export const addYears = (iso: string, n: number) => {
  const [y, m, d] = iso.split("-").map(Number), last = new Date(Date.UTC(y + n, m, 0)).getUTCDate()
  return `${y + n}-${String(m).padStart(2, "0")}-${String(Math.min(d, last)).padStart(2, "0")}`
}
/** 끝나는 날이 지난 팀(읽기 전용) */
export const isEnded = (t: Team | null) => !!t?.ended
/** R94: 끝났거나 삭제가 예약된 팀은 쓰기를 막는다(서버와 같게). 끝난 팀 안내·늘리기는 isEnded로 */
export const isLocked = (t: Team | null) => !!t?.ended || !!t?.deletionAt

// 받침 있으면 a, 없으면 b. 끝의 괄호·따옴표는 건너뛰고, 숫자는 읽는 소리로(1·3·6·7·8·0은 받침). 영문 등은 b
export const jo = (w: string, a: string, b: string) => {
  const ch = w.replace(/[\s)\]}"'”’.!?]+$/, "").slice(-1)
  if (/\d/.test(ch)) return "013678".includes(ch) ? a : b
  const c = ch.charCodeAt(0) - 0xac00
  return c >= 0 && c < 11172 && c % 28 ? a : b
}

/** P4 연결 끊김: 브라우저가 아는 온라인 여부 */
const onlineSub = (f: () => void) => { addEventListener("online", f); addEventListener("offline", f); return () => { removeEventListener("online", f); removeEventListener("offline", f) } }
export const useOnline = () => useSyncExternalStore(onlineSub, () => navigator.onLine, () => true)

/** 결정 장부를 마크다운 파일로 받는다. 실패하면 오류 JSON이 파일로 받아지지 않게 먼저 받아 본다 */
export async function downloadLedger(t: string | number, name?: string) {
  const r = await fetch(`/api/teams/${t}/export`).catch(() => { throw new Error("인터넷 연결을 확인하고 다시 해 주세요") })
  // 로그인 풀림·동의 전이면 api()처럼 그 화면으로
  if (r.status === 401 || r.status === 428) {
    if (r.status === 401) forgetLedger()
    window.location.href = `${r.status === 401 ? "/login" : "/consent"}?next=${encodeURIComponent(window.location.pathname + window.location.search)}`
    return new Promise<void>(() => {}) // api()처럼 끝내지 않는다(이동 중 '내보내는 중'이 풀리지 않게)
  }
  if (!r.ok) throw new Error("내보내지 못했어요. 잠시 뒤 다시 해 주세요")
  const url = URL.createObjectURL(await r.blob())
  const a = Object.assign(document.createElement("a"), { href: url, download: `${(name ?? "팀로그").replace(/[\\/:*?"<>|\u0000-\u001f]/g, "_").replace(/[. ]+$/, "").slice(0, 80)} 결정 장부.md` })
  a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000) // 바로 지우면 사파리·파이어폭스에서 못 받는다
}

/** 화면 너비 조건(미디어 쿼리). 서버 렌더에서는 false */
export const useMedia = (q: string) => useSyncExternalStore(
  // R99: 구독 함수가 렌더마다 바뀌면 매번 풀고 다시 건다
  useCallback((f: () => void) => { const m = matchMedia(q); m.addEventListener("change", f); return () => m.removeEventListener("change", f) }, [q]),
  () => matchMedia(q).matches, () => false)
