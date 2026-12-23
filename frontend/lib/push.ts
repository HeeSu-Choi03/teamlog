import { api } from "@/lib/api"

export type PushPrefs = { ready: boolean; publicKey: string | null; off: string[]; quiet: boolean; teams: { id: number; name: string; muted: boolean }[] }

const key = (b64: string) => Uint8Array.from(atob(b64.replace(/-/g, "+").replace(/_/g, "/")), c => c.charCodeAt(0))

/** 이 기기에서 푸시를 받고 있는지: 브라우저 구독이 이 계정으로 서버에도 있어야 켜짐.
 *  브라우저 구독만 남았으면(등록 실패, 탈퇴 뒤 다시 가입 등) 다시 등록해 보고, 안 되면 꺼짐 */
export async function pushOn(): Promise<boolean> {
  if (!("serviceWorker" in navigator) || !("PushManager" in window)) return false
  if (typeof Notification !== "undefined" && Notification.permission !== "granted") return false // R180: 기기에서 알림을 끄면 꺼짐으로 보이게(켜기 흐름의 안내를 탄다)
  const reg = await navigator.serviceWorker.getRegistration()
  const sub = await reg?.pushManager.getSubscription()
  if (!sub) return false
  const { registered } = await api<{ registered: boolean }>("/notices/push/status", { body: { endpoint: sub.endpoint } })
  if (registered) return true
  return api("/notices/push/subscribe", { body: sub.toJSON() }).then(() => true, () => false)
}

/** R86: 이 기기의 구독이 지금 계정 것이 아니면(로그아웃 없이 계정이 바뀜) 브라우저 구독을 푼다. 다시 받으려면 알림 설정에서 켠다 */
export async function dropForeignPush(): Promise<void> {
  if (!("serviceWorker" in navigator) || !("PushManager" in window)) return
  const sub = await (await navigator.serviceWorker.getRegistration())?.pushManager.getSubscription()
  if (!sub) return
  const { registered } = await api<{ registered: boolean }>("/notices/push/status", { body: { endpoint: sub.endpoint } })
  if (!registered) await sub.unsubscribe()
}

/** P6 알림 켜기: 권한을 묻고 구독해 서버에 알린다. 실패하면 이유를 문장으로 */
export async function enablePush(publicKey: string): Promise<void> {
  if (!("serviceWorker" in navigator) || !("PushManager" in window) || !("Notification" in window))
    throw new Error("이 브라우저에서는 알림을 받을 수 없어요. 홈 화면에 추가한 뒤 그 앱에서 켜 주세요")
  if (await Notification.requestPermission() !== "granted") throw new Error("알림이 허용되지 않았어요. 브라우저 설정에서 허용해 주세요")
  // 워커가 아직 없으면(개발 서버 등) 영원히 기다리지 않게 5초
  const reg = await Promise.race([navigator.serviceWorker.ready, new Promise<never>((_, no) => setTimeout(() => no(new Error("알림 준비 중이에요. 잠시 뒤 다시 해 주세요")), 5000))])
  await (await reg.pushManager.getSubscription())?.unsubscribe() // R151: 다른 키로 만든 옛 구독이 있으면 새로 만들 수 없다
  const sub = await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key(publicKey) })
  await api("/notices/push/subscribe", { body: sub.toJSON() })
}

/** 이 기기 알림 끄기. 로그아웃 앞에서도 부르므로 막히지 않게: 서버 해지는 3초까지만 기다리고
 *  실패해도(동의 전 428·연결 끊김) 넘어간 뒤 브라우저 구독을 푼다. api()는 428에서 동의 화면으로 가 버려 쓰지 않는다 */
export async function disablePush(): Promise<void> {
  if (!("serviceWorker" in navigator)) return
  const reg = await navigator.serviceWorker.getRegistration()
  const sub = await reg?.pushManager.getSubscription()
  if (!sub) return
  await fetch("/api/notices/push/unsubscribe", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ endpoint: sub.endpoint }), signal: AbortSignal.timeout(3000),
  }).catch(() => {})
  await sub.unsubscribe().catch(() => false)
}
