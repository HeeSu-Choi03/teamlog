import { api } from "@/lib/api"

export type PushPrefs = { ready: boolean; publicKey: string | null; off: string[]; quiet: boolean; teams: { id: number; name: string; muted: boolean }[] }

const key = (b64: string) => Uint8Array.from(atob(b64.replace(/-/g, "+").replace(/_/g, "/")), c => c.charCodeAt(0))

/** 이 기기에서 푸시를 받고 있는지(서비스 워커가 없으면 false) */
export async function pushOn(): Promise<boolean> {
  if (!("serviceWorker" in navigator) || !("PushManager" in window)) return false
  const reg = await navigator.serviceWorker.getRegistration()
  return !!(await reg?.pushManager.getSubscription())
}

/** P6 알림 켜기: 권한을 묻고 구독해 서버에 알린다. 실패하면 이유를 문장으로 */
export async function enablePush(publicKey: string): Promise<void> {
  if (!("serviceWorker" in navigator) || !("PushManager" in window) || !("Notification" in window))
    throw new Error("이 브라우저에서는 알림을 받을 수 없어요. 홈 화면에 추가한 뒤 그 앱에서 켜 주세요")
  if (await Notification.requestPermission() !== "granted") throw new Error("알림이 허용되지 않았어요. 브라우저 설정에서 허용해 주세요")
  // 워커가 아직 없으면(개발 서버 등) 영원히 기다리지 않게 5초
  const reg = await Promise.race([navigator.serviceWorker.ready, new Promise<never>((_, no) => setTimeout(() => no(new Error("알림 준비 중이에요. 잠시 뒤 다시 해 주세요")), 5000))])
  const sub = await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key(publicKey) })
  await api("/notices/push/subscribe", { body: sub.toJSON() })
}

export async function disablePush(): Promise<void> {
  if (!("serviceWorker" in navigator)) return
  const reg = await navigator.serviceWorker.getRegistration()
  const sub = await reg?.pushManager.getSubscription()
  if (!sub) return
  await api("/notices/push/unsubscribe", { body: { endpoint: sub.endpoint } }).catch(() => {})
  await sub.unsubscribe()
}
