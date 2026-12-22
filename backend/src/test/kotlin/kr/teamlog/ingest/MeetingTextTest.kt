package kr.teamlog.ingest

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class MeetingTextTest {
    private val names = setOf("민재", "하린", "김교수")
    private fun known(s: String) = s in names || MeetingText.GENERIC.matches(s)

    @Test
    fun `클로바노트 모양 - 이름 시간 머리줄 뒤 내용`() {
        val t = MeetingText.turns("참석자 1 00:00\n중간점검은 도서관 세미나실 2\n\n민재 01:05\n좋아요\n그날 봐요", ::known)
        assertEquals(listOf("참석자 1" to 0L, "민재" to 65L), t.map { it.speaker to it.offsetSec })
        assertEquals("좋아요\n그날 봐요", t[1].text)
    }

    @Test
    fun `이름 콜론 - 아는 이름만 사람으로 본다`() {
        val t = MeetingText.turns("하린: 발표는 제가 할게요\n회의 결론: 18일로", ::known)
        assertEquals(listOf<String?>("하린"), t.map { it.speaker })
        assertEquals("발표는 제가 할게요\n회의 결론: 18일로", t[0].text)
    }

    @Test
    fun `srt와 vtt - 번호·시간 줄은 빼고 경과 시간은 남긴다`() {
        val srt = "1\n00:00:01,000 --> 00:00:03,000\n민재: 시작할게요\n\n2\n00:02:10,500 --> 00:02:12,000\n자료는 금요일까지"
        val s = MeetingText.turns(srt, ::known)
        assertEquals(listOf("민재" to 1L, null to 130L), s.map { it.speaker to it.offsetSec })
        val vtt = "WEBVTT\n\nNOTE 메모\n지워질 줄\n\n00:01:00.000 --> 00:01:02.000\n<v 김교수>범위를 줄이세요</v>"
        val v = MeetingText.turns(vtt, ::known)
        assertEquals(listOf(MeetingText.Turn("김교수", 60, "범위를 줄이세요")), v)
    }

    @Test
    fun `R170 - 시각으로 끝나는 말 줄은 머리줄이 아니다`() {
        val c = MeetingText.turns("하린: 회의는 10:00\n민재 01:05\n좋아요", ::known)
        assertEquals("하린", c[0].speaker); assertEquals("회의는 10:00", c[0].text)
        val v = MeetingText.turns("WEBVTT\n\n00:00:05.000 --> 00:00:09.000\n<v 하린>다음 회의\n내일 오후 3:30\n", ::known)
        assertEquals(1, v.size); assertEquals("하린", v[0].speaker); assertEquals(5L, v[0].offsetSec)
    }

    @Test
    fun `말한 사람이 없는 요약도 받고 긴 덩어리는 나눈다`() {
        val long = (1..300).joinToString("\n") { "줄$it 내용입니다" }
        val t = MeetingText.turns(long, ::known)
        assert(t.size > 1 && t.all { it.speaker == null && it.text.length <= MeetingText.MAX_TURN })
        assertEquals(long.replace("\n", ""), t.joinToString("") { it.text.replace("\n", "") })
    }

    @Test
    fun `모르는 이름 머리줄은 앞 사람 말에 붙지 않고 새 덩어리(unsure)로, 그 줄도 남긴다`() {
        val t = MeetingText.turns("민재 00:00\n안녕\n\n하린님 00:10\n비밀", ::known)
        assertEquals(listOf(Triple("민재", false, "안녕"), Triple("하린님", true, "하린님 00:10\n비밀")), t.map { Triple(it.speaker, it.unsure, it.text) })
    }

    @Test
    fun `자막이 아니면 화살표·숫자 줄·꺾쇠를 그대로 둔다`() {
        val t = MeetingText.turns("예산 A --> B 로 옮김\n100\nNOTE 중요\na<b 이면 List<String>", ::known)
        assertEquals("예산 A --> B 로 옮김\n100\nNOTE 중요\na<b 이면 List<String>", t.single().text)
    }

    @Test
    fun `닫히지 않은 꺾쇠가 많은 자막 줄도 빨리 끝난다`() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\n" + "<a".repeat(150_000)
        val ms = kotlin.system.measureTimeMillis { MeetingText.turns(srt, ::known) }
        assert(ms < 3000) { "${ms}ms" }
    }
}
