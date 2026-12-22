import type { MetadataRoute } from "next"

/** 설치하면 안드로이드 공유 메뉴에 팀로그가 뜬다(카톡 메시지 → /share?text=) */
export default function manifest(): MetadataRoute.Manifest {
  return {
    name: "팀로그", short_name: "팀로그", start_url: "/", display: "standalone",
    background_color: "#f8f5f2", theme_color: "#f8f5f2", // R144: 화면 배경(--bg)과 같게
    id: "/", scope: "/", lang: "ko",
    icons: [
      { src: "/icon-192.png", sizes: "192x192", type: "image/png", purpose: "any" },
      { src: "/icon-512.png", sizes: "512x512", type: "image/png", purpose: "any" },
      { src: "/icon-maskable-512.png", sizes: "512x512", type: "image/png", purpose: "maskable" },
      { src: "/icon.svg", sizes: "any", type: "image/svg+xml", purpose: "any" },
    ],
    share_target: { action: "/share", method: "GET", params: { text: "text", url: "url" } },
  }
}
