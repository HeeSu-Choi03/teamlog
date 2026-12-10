package kr.teamlog.llm

import kr.teamlog.extract.DecisionExtractor
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class LlmConfig {
    /** 키가 없으면 정리 요청 때 실패한다(앱 시작은 막지 않음) */
    @Bean
    @ConditionalOnMissingBean
    fun llmClient(
        @Value("\${teamlog.llm.base-url:https://dku-chat.kloud.zone/llm}") baseUrl: String,
        @Value("\${teamlog.llm.model:local/qwen3.8-flash}") model: String,
        @Value("\${DKU_API_KEY:}") key: String,
    ): LlmClient = if (key.isBlank()) LlmClient { _, _ -> error("AI 키(DKU_API_KEY)가 설정되지 않았어요") } else MessagesApiClient(baseUrl, key, model)

    @Bean
    fun decisionExtractor(llm: LlmClient) = DecisionExtractor(llm)
}
