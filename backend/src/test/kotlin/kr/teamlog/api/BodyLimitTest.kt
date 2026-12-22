package kr.teamlog.api

import jakarta.servlet.http.HttpServletRequest
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BodyLimitTest {
    /** 길이를 안 밝힌(chunked) 요청 */
    private fun chunked(n: Int) = object : MockHttpServletRequest("POST", "/api/x") {
        override fun getContentLengthLong() = -1L
        override fun getContentLength() = -1
    }.apply { setContent(ByteArray(n)) }

    @Test
    fun `길이를 안 밝힌 본문도 10MB 넘게 읽으면 막는다`() {
        val read = { req: HttpServletRequest -> var got = 0; BodyLimit().doFilter(req, MockHttpServletResponse()) { r, _ -> got = (r as HttpServletRequest).inputStream.readAllBytes().size }; got }
        assertEquals(1000, read(chunked(1000)))
        assertFailsWith<TooLarge> { read(chunked(10 * 1024 * 1024 + 1)) }
        val res = MockHttpServletResponse()
        BodyLimit().doFilter(MockHttpServletRequest("POST", "/api/x").apply { setContent(ByteArray(10 * 1024 * 1024 + 1)) }, res) { _, _ -> error("안 와야 함") }
        assertEquals(413, res.status)
    }

    @Test
    fun `다른 사이트에서 보낸 바꾸는 요청은 막고, 같은 곳·서버 간 호출은 통과`() {
        val f = SameOrigin("https://teamlog.example")
        fun run(method: String, vararg h: Pair<String, String>): Int {
            val req = MockHttpServletRequest(method, "/api/x").apply { serverName = "api.teamlog.example"; serverPort = 443; h.forEach { (k, v) -> addHeader(k, v) } }
            val res = MockHttpServletResponse(); var passed = false
            f.doFilter(req, res) { _, _ -> passed = true }
            return if (passed) 200 else res.status
        }
        assertEquals(403, run("POST", "Origin" to "https://evil.example"))
        assertEquals(403, run("DELETE", "Origin" to "null"))
        assertEquals(403, run("POST", "Referer" to "http://teamlog.example.evil.example/x"))
        assertEquals(200, run("POST", "Origin" to "https://teamlog.example"))
        assertEquals(200, run("POST", "Origin" to "http://localhost:3210", "X-Forwarded-Host" to "localhost:3210")) // 화면 프록시 뒤
        assertEquals(200, run("POST", "Origin" to "https://app.example", "X-Forwarded-Host" to "app.example", "X-Forwarded-Proto" to "https"))
        assertEquals(403, run("POST", "Origin" to "https://app.example:8443", "X-Forwarded-Host" to "app.example", "X-Forwarded-Proto" to "https")) // 같은 호스트 다른 포트
        assertEquals(200, run("POST")) // 슬랙 이벤트 같은 서버 간 호출
        assertEquals(200, run("GET", "Origin" to "https://evil.example"))
    }
}
