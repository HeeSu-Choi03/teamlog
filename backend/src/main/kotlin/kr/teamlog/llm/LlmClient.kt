package kr.teamlog.llm

import org.springframework.http.MediaType
import org.springframework.web.client.RestClient

/** AI 공급자를 갈아 끼우기 위한 최소 경계. 공급자는 아직 정하지 않음(기획안 11장). */
/** AI를 지금 쓸 수 없음(키 없음, 응답 이상). 화면에는 내부 사유 대신 "잠시 뒤 다시"로 */
class AiUnavailable(reason: String) : RuntimeException(reason)
/** R166: 답이 출력 한도에서 잘림. 같은 입력을 다시 보내도 또 잘리므로 부르는 쪽이 입력을 나눈다 */
class AiTruncated : RuntimeException("출력 한도에서 잘림")

fun interface LlmClient {
    fun complete(system: String, user: String): String
}

/**
 * Anthropic Messages API 형식(/v1/messages)을 받는 게이트웨이용 클라이언트.
 * 개발 중엔 dku-chat 게이트웨이의 무료 모델로 시험한다. 키는 환경변수로만 받는다.
 */
class MessagesApiClient(
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val maxTokens: Int = 8192,
) : LlmClient {
    // 연결 10초, 응답 2분: 막힌 AI 호출이 정리 스레드를 영영 잡지 않게
    private val http = RestClient.builder().baseUrl(baseUrl.trimEnd('/'))
        .requestFactory(org.springframework.http.client.SimpleClientHttpRequestFactory().apply { setConnectTimeout(java.time.Duration.ofSeconds(10)); setReadTimeout(java.time.Duration.ofMinutes(2)) })
        .build()

    override fun complete(system: String, user: String): String {
        val res = http.post().uri("/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                mapOf(
                    "model" to model,
                    "max_tokens" to maxTokens,
                    "system" to system,
                    "messages" to listOf(mapOf("role" to "user", "content" to user)),
                ),
            )
            .retrieve()
            .body(Map::class.java) ?: throw AiUnavailable("빈 응답")
        // 생각(thinking) 블록은 빼고 text 블록만 잇는다
        val blocks = res["content"] as? List<*> ?: throw AiUnavailable("content 없음")
        if (res["stop_reason"] == "max_tokens") throw AiTruncated()
        return blocks.filterIsInstance<Map<*, *>>().filter { it["type"] == "text" }.joinToString("") { it["text"] as? String ?: "" }
    }
}
