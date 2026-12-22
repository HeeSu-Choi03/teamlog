package kr.teamlog.parser

import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class KakaoParserTest {
    private val dir = File("../fixtures/kakao")

    /** TS 파서와 같은 정답 파일을 쓴다. 두 구현이 어긋나면 여기서 깨진다. */
    @TestFactory
    fun fixtures(): List<DynamicTest> =
        dir.listFiles { f -> f.name.endsWith(".txt") }!!.sorted().map { f ->
            DynamicTest.dynamicTest(f.name) {
                val expected = File(dir, f.name.removeSuffix(".txt") + ".expected").readText()
                assertEquals(expected, KakaoParser.canonical(KakaoParser.parse(f.readText())))
            }
        }

    @Test
    fun `오전 12시는 0시, 오후 12시는 12시`() {
        val r = KakaoParser.parse("2026년 1월 1일 오전 12:05, 가 : a\n2026년 1월 1일 오후 12:05, 가 : b\n")
        assertEquals(listOf("2026-01-01T00:05", "2026-01-01T12:05"), r.messages.map { it.at })
    }

    @Test
    fun `같은 작성자 같은 분 메시지는 순번으로 구분`() {
        val r = KakaoParser.parse("2026년 1월 1일 오후 1:00, 가 : 같음\n2026년 1월 1일 오후 1:00, 가 : 같음\n")
        assertEquals(listOf(0, 1), r.messages.map { it.seq })
        assertNotEquals(r.messages[0].key, r.messages[1].key)
    }

    @Test
    fun `시스템 메시지와 알 수 없는 줄은 건너뛴 수로 센다`() {
        val r = KakaoParser.parse("엉뚱한 줄\n2026년 1월 1일 오후 1:00, 하린님이 들어왔습니다.\n")
        assertEquals(0, r.messages.size)
        assertEquals(2, r.skipped)
        assertEquals(KakaoFormat.ANDROID, r.format)
    }

    @Test
    fun `없는 날짜·시각의 줄은 메시지가 아니라 앞 메시지 본문으로 본다`() {
        val r = KakaoParser.parse("2026년 1월 1일 오후 1:00, 가 : 앞\n2026년 2월 30일 오후 1:00, 나 : 가짜\n")
        assertEquals(1, r.messages.size)
        assertEquals("앞\n2026년 2월 30일 오후 1:00, 나 : 가짜", r.messages[0].body)
    }
}
