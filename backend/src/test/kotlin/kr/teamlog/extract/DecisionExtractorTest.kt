package kr.teamlog.extract

import kr.teamlog.llm.MessagesApiClient
import kr.teamlog.parser.KakaoParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DecisionExtractorTest {
    private val msgs = KakaoParser.parse(File("../fixtures/kakao/android_ko.txt").readText()).messages
    private val k = msgs.associate { it.body.lineSequence().first() to it.key }

    @Test
    fun `근거 키가 없거나 지어낸 키인 결과는 버린다`() {
        val fake = """
            생각 중... ```json
            {"decisions":[
              {"topic":"최종 발표일","value":"12월 17일(목) 15시","previous":"12월 18일(금)","status":"confirmed","evidence":["${k["교수님이 발표 17일 목요일 3시로 당기셨대"]}"]},
              {"topic":"회식","value":"금요일","evidence":[]},
              {"topic":"장소","value":"도서관","evidence":["deadbeefdeadbeef"]}
            ],"todos":[{"task":"표를 3쪽에 넣기","owner":"도윤","evidence":["${k["표 : 3쪽에 넣을게"]}"]}]}
            ```
        """.trimIndent()
        val r = DecisionExtractor { _, _ -> fake }.extract(msgs)
        assertEquals(listOf("최종 발표일"), r.decisions.map { it.topic })
        assertEquals("12월 18일(금)", r.decisions[0].previous)
        assertEquals(listOf("도윤"), r.todos.map { it.owner })
    }

    @Test
    fun `R166 - 답이 출력 한도에서 잘리면 대화를 나눠 묻고 합친다`() {
        var calls = 0
        val ex = DecisionExtractor { _, user ->
            calls++
            val keys = Regex("""^\[([^\]]+)] """, RegexOption.MULTILINE).findAll(user.substringAfter("<chat>")).map { it.groupValues[1] }.distinct().toList()
            if (keys.size > 1) throw kr.teamlog.llm.AiTruncated()
            """{"decisions":[{"topic":"주제${keys[0]}","value":"v","status":"confirmed","evidence":["${keys[0]}"]}]}"""
        }
        val r = ex.extract(msgs.take(4))
        assertEquals(4, r.decisions.size)
        assertTrue(calls >= 7) // 4개 → 2+2 → 1+1+1+1
    }

    @Test
    fun `JSON 앞뒤 잡글과 깨진 항목을 견딘다`() {
        val ex = DecisionExtractor { _, _ -> "" }
        val raw = "생각 {중} \n```json\n{\"decisions\":[{\"topic\":null,\"value\":\"x\"},{\"topic\":\"t\",\"value\":\"v\",\"status\":\"DROP\"}]}\n``` 설명 }"
        val r = ex.parse(raw)
        assertEquals(listOf("t"), r.decisions.map { it.topic })
        assertFailsWith<ExtractionFailed> { ex.parse("JSON 없음") }
    }

    @Test
    fun `이상한 status는 tentative로, 응답을 못 읽으면 한 번 더 묻는다`() {
        var calls = 0
        val ev = k.getValue("다들 괜찮지?")
        val ex = DecisionExtractor { _, _ ->
            if (calls++ == 0) "엉망" else """{"decisions":[{"topic":"t","value":"v","status":"CONFIRMED","evidence":["$ev"]}]}"""
        }
        assertEquals("tentative", ex.extract(msgs).decisions.single().status)
        assertEquals(2, calls)
    }

    /** dku 게이트웨이 무료 모델로 실제 호출. DKU_API_KEY가 있을 때만 돈다(CI에서는 건너뜀). */
    @Test
    @EnabledIfEnvironmentVariable(named = "DKU_API_KEY", matches = ".+")
    fun `실제 모델로 발표일 번복을 잡는다`() {
        val llm = MessagesApiClient(
            baseUrl = System.getenv("LLM_BASE_URL") ?: "https://dku-chat.kloud.zone/llm",
            apiKey = System.getenv("DKU_API_KEY"),
            model = System.getenv("LLM_MODEL") ?: "local/qwen3.8-flash",
        )
        val r = DecisionExtractor(llm).extract(msgs)
        println("LIVE decisions=${r.decisions}")
        println("LIVE todos=${r.todos}")
        val date = r.decisions.firstOrNull { "발표" in it.topic }
        assertTrue(date != null && "17" in date.value, "발표일 결정을 17일로 잡아야 함: ${r.decisions}")
    }
}
