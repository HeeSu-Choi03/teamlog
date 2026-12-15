// 끊긴 채로 열기: 화면(HTML)은 네트워크 먼저·끊기면 저장본, 정적 파일은 저장본 먼저. API는 건드리지 않는다(데이터는 탭의 sessionStorage)
const CACHE = "teamlog-v1"
const keyOf = url => { const u = new URL(url, self.location.origin); return u.origin + u.pathname } // 쿼리(?text= 등)는 빼고 경로로
const put = (key, res) => caches.open(CACHE).then(c => c.put(key, res)).catch(() => {})

self.addEventListener("install", () => self.skipWaiting())
self.addEventListener("activate", e => e.waitUntil(
  caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim()),
))

// 화면이 지금 경로와 불러온 정적 파일을 알려 준다: 처음 연 문서는 워커 등록 전에 받아서 fetch를 거치지 않았으니 여기서 채운다
self.addEventListener("message", e => {
  const urls = (e.data && e.data.cache) || []
  e.waitUntil(Promise.all(urls.map(u => fetch(u, { credentials: "same-origin" })
    .then(res => res.ok && res.type === "basic" ? put(keyOf(u), res) : null).catch(() => {}))))
})

self.addEventListener("fetch", e => {
  const r = e.request
  const u = new URL(r.url)
  if (r.method !== "GET" || u.origin !== self.location.origin || u.pathname.startsWith("/api/")) return
  if (u.pathname.startsWith("/_next/static/")) {
    e.respondWith(caches.match(r).then(hit => hit || fetch(r).then(res => {
      if (res.ok) e.waitUntil(put(r, res.clone()))
      return res
    })))
  } else if (r.mode === "navigate") {
    const key = keyOf(r.url)
    e.respondWith(fetch(r).then(res => {
      if (res.ok && res.type === "basic") e.waitUntil(put(key, res.clone()))
      return res
    }).catch(() => caches.match(key).then(hit => hit || caches.match(u.origin + "/")).then(hit => hit || Response.error())))
  }
})

// 푸시: 서버가 보낸 {title, body, url}을 띄우고, 누르면 그 화면으로(열린 창이 있으면 그 창을)
self.addEventListener("push", e => {
  let m = {}
  try { m = e.data ? e.data.json() : {} } catch { m = { body: e.data && e.data.text() } }
  e.waitUntil(self.registration.showNotification(m.title || "팀로그", { body: m.body || "", data: { url: m.url || "/" }, icon: "/icon-192.png", lang: "ko" }))
})
self.addEventListener("notificationclick", e => {
  e.notification.close()
  let url
  try { url = new URL((e.notification.data && e.notification.data.url) || "/", self.location.origin) } catch { url = new URL("/", self.location.origin) }
  if (url.origin !== self.location.origin) url = new URL("/", self.location.origin)
  e.waitUntil(self.clients.matchAll({ type: "window", includeUncontrolled: true }).then(ws => {
    const w = ws.find(x => new URL(x.url).origin === url.origin)
    return w ? w.focus().then(f => f.navigate(url.href)).catch(() => self.clients.openWindow(url.href)) : self.clients.openWindow(url.href)
  }))
})
