package kr.teamlog.ask

import kr.teamlog.ledger.LedgerDecision
import kr.teamlog.llm.LlmClient
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import kr.teamlog.ledger.LedgerService
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AskServiceTest {
    private val book = listOf(LedgerDecision(7, "최종 발표일", "12월 17일(목) 15시", "AI_CONFIDENT", listOf("12월 18일(금)", "12월 17일(목) 15시")))

    private fun svc(reply: String, seen: MutableList<String> = mutableListOf()) =
        AskService(mock(LedgerService::class.java), LlmClient { _, user -> seen += user; reply }, mock(org.springframework.jdbc.core.simple.JdbcClient::class.java))

    @Test
    fun `근거 결정이 있으면 답하고 바뀐 과정을 함께 보낸다`() {
        val seen = mutableListOf<String>()
        val a = svc("""{"answer":"12월 17일(목) 15시예요.","decisions":[7]}""", seen).answer(book, "발표 언제야?")
        assertEquals(listOf(7L), a.decisionIds)
        assertTrue("12월 18일(금) → 12월 17일(목) 15시" in seen.single())
    }

    @Test
    fun `근거가 없거나 없는 번호를 대면 장부에 없어요, 응답이 깨지면 실패`() {
        assertFalse(svc("""{"answer":"제주도요","decisions":[]}""").answer(book, "MT 어디?").found)
        assertFalse(svc("""{"answer":"제주도요","decisions":[99]}""").answer(book, "MT 어디?").found)
        kotlin.test.assertFailsWith<IllegalStateException> { svc("이상한 응답").answer(book, "MT 어디?") } // R125: 깨진 응답은 실패로(하루 횟수를 돌려준다)
        assertFalse(svc("x").answer(emptyList(), "MT 어디?").found)
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "DKU_API_KEY", matches = ".+")
    fun `실제 모델로 답하고 없는 건 없다고 한다`() {
        val llm = kr.teamlog.llm.MessagesApiClient("https://dku-chat.kloud.zone/llm", System.getenv("DKU_API_KEY"), "local/qwen3.8-flash")
        val s = AskService(mock(LedgerService::class.java), llm, mock(org.springframework.jdbc.core.simple.JdbcClient::class.java))
        val yes = s.answer(book, "발표 언제야?")
        val no = s.answer(book, "MT 장소 어디로 정했어?")
        println("LIVE yes=$yes no=$no")
        assertTrue(yes.found && "17" in yes.text)
        assertFalse(no.found)
    }
}
