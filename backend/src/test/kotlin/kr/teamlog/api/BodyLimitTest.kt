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
}
