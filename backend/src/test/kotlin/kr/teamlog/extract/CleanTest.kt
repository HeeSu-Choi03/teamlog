package kr.teamlog.extract

import kr.teamlog.extract.DecisionExtractor.Companion.clean
import kr.teamlog.extract.DecisionExtractor.Companion.split
import kr.teamlog.extract.DecisionExtractor.Companion.tidy
import kr.teamlog.parser.KakaoMessage
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun cp(vararg c: Int) = c.joinToString("") { String(Character.toChars(it)) }

class CleanTest {
    private val smile = cp(0x1F600)

    @Test
    fun `자를 때 서로게이트 쌍을 가르지 않는다`() {
        assertEquals("a$smile…", clean("a$smile$smile$smile", 2))
        assertEquals(listOf("a$smile", "$smile$smile"), split("a$smile$smile$smile", 2))
    }

    @Test
    fun `보이지 않는 서식 문자는 지우고 탭은 공백, 줄 구분은 슬래시`() {
        val hidden = "a" + cp(0x202E) + "b" + cp(0x2066) + "c" + cp(0x200B) + "d" + cp(0xE0041, 0xE0042)
        assertEquals("abcd", clean(hidden))
        assertEquals("일정 18일", clean("일정\t18일"))
        assertEquals("a / b", clean("a" + cp(0x2028) + "b"))
    }

    @Test
    fun `AI가 장부 줄의 기준 시각을 따라 써도 떼어 낸다`() {
        assertEquals("17일", tidy("17일 (기준 2026-12-09T14:00)", 200))
        assertEquals("a b", tidy("a" + cp(0) + "b", 200))
    }

    @Test
    fun `긴 메시지는 자르지 않고 이어서 여러 줄로 보낸다`() {
        val inputs = mutableListOf<String>()
        val body = "가".repeat(5000) + " 끝 결정: 18일"
        DecisionExtractor { _, u -> inputs += u; "{\"decisions\":[],\"todos\":[]}" }
            .extract(listOf(KakaoMessage("민재", "2026-12-10T10:00", 0, body, "k1")))
        val u = inputs.single()
        assertTrue("18일" in u)
        assertEquals(2, u.lines().count { it.startsWith("[k1]") })
        assertTrue(u.lines().any { it.startsWith("[k1]") && "(이어서)" in it })
    }

    @Test
    fun `이름 비교는 전각·분해 한글·보이지 않는 글자를 같은 이름으로 본다`() {
        val n = kr.teamlog.ingest.normName("하린")
        assertEquals(n, kr.teamlog.ingest.normName(java.text.Normalizer.normalize("하린", java.text.Normalizer.Form.NFD)))
        assertEquals(n, kr.teamlog.ingest.normName("하" + cp(0x3164) + "린" + cp(0xFE0F)))
        assertEquals("harin", kr.teamlog.ingest.normName(cp(0xFF28) + "arin"))
        assertEquals("", kr.teamlog.ingest.normName(cp(0x3164, 0x200B)))
        assertEquals("i", kr.teamlog.ingest.normName(cp(0x130)))
        assertEquals(cp(0x1FAE9), kr.teamlog.ingest.normName(cp(0x1FAE9))) // JDK가 모르는 새 이모지도 이름으로 남는다
    }
}
