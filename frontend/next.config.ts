import type { NextConfig } from "next"

// 화면과 API를 같은 출처로: /api/* 를 백엔드(Spring)로 넘겨 세션 쿠키가 그대로 따라가게 한다
const backend = process.env.BACKEND_URL ?? "http://localhost:8080"

const nextConfig: NextConfig = {
  // 다른 사이트 틀 안에 넣지 못하게, 파일 형식 추측·주소 새기·쓰지 않는 기기 권한 막기(마이크는 앱 안 녹음 C5 때문에 이 사이트만)
  async headers() {
    return [{
      source: "/:path*",
      headers: [
        { key: "Content-Security-Policy", value: "frame-ancestors 'none'" },
        { key: "X-Content-Type-Options", value: "nosniff" },
        { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
        { key: "Permissions-Policy", value: "camera=(), microphone=(self), geolocation=()" },
      ],
    }]
  },
  async rewrites() {
    return [{ source: "/api/:path*", destination: `${backend}/api/:path*` }]
  },
}

export default nextConfig
