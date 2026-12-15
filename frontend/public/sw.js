// 끊긴 채로 열기: 화면(HTML)은 네트워크 먼저·끊기면 저장본, 정적 파일은 저장본 먼저. API는 건드리지 않는다(데이터는 탭의 sessionStorage)
const CACHE = "teamlog-v1"

self.addEventListener("install", () => self.skipWaiting())
self.addEventListener("activate", e => e.waitUntil(
  caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim()),
))

self.addEventListener("fetch", e => {
  const r = e.request
  const u = new URL(r.url)
  if (r.method !== "GET" || u.origin !== self.location.origin || u.pathname.startsWith("/api/")) return
  if (u.pathname.startsWith("/_next/static/")) {
    e.respondWith(caches.match(r).then(hit => hit || fetch(r).then(res => {
      if (res.ok) { const c = res.clone(); caches.open(CACHE).then(cc => cc.put(r, c)) }
      return res
    })))
  } else if (r.mode === "navigate") {
    const key = u.origin + u.pathname // 쿼리(?text= 등)는 빼고 경로로만 저장
    e.respondWith(fetch(r).then(res => {
      if (res.ok && res.type === "basic") { const c = res.clone(); caches.open(CACHE).then(cc => cc.put(key, c)) }
      return res
    }).catch(() => caches.match(key).then(hit => hit || caches.match(u.origin + "/")).then(hit => hit || Response.error())))
  }
})
