import type { NextConfig } from "next"

// 화면과 API를 같은 출처로: /api/* 를 백엔드(Spring)로 넘겨 세션 쿠키가 그대로 따라가게 한다
const backend = process.env.BACKEND_URL ?? "http://localhost:8080"

const nextConfig: NextConfig = {
  async rewrites() {
    return [{ source: "/api/:path*", destination: `${backend}/api/:path*` }]
  },
}

export default nextConfig
