package kr.teamlog.ingest

import kr.teamlog.parser.KakaoMessage
import org.springframework.web.client.RestClient
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneId

/** 디스코드 채널 메시지 한 쪽(after 다음부터 최대 100개). 테스트에서는 가짜로 바꿔 끼운다 */
interface DiscordApi {
    fun messages(channel: String, after: Long): List<Map<String, Any?>>

    /** 봇에 '메시지 내용' 권한이 켜져 있는지. 꺼져 있으면 봇을 부른 글 말고는 본문이 빈 채로 온다 */
    fun canReadContent(): Boolean
    /** 채널이 속한 서버(길드) id */
    fun guildOf(channel: String): String? = null
}

/** 봇 토큰으로 부르는 실제 API. 토큰은 호출하는 쪽이 저장소에서 꺼내 넘긴다 */
class DiscordWebApi(private val token: String, baseUrl: String = "https://discord.com/api/v10") : DiscordApi {
    private val http = RestClient.builder().baseUrl(baseUrl.trimEnd('/')).requestFactory(timeouts()).build()

    /** 앱 flags의 GATEWAY_MESSAGE_CONTENT(1<<18) 또는 _LIMITED(1<<19)가 켜져 있으면 읽을 수 있다 */
    override fun canReadContent(): Boolean {
        val app = http.get().uri("/applications/@me").header("Authorization", "Bot $token").retrieve().body(Map::class.java)
        val flags = (app?.get("flags") as? Number)?.toLong() ?: 0L
        return flags and ((1L shl 18) or (1L shl 19)) != 0L
    }

    override fun guildOf(channel: String): String? =
        http.get().uri("/channels/{id}", channel).header("Authorization", "Bot $token").retrieve().body(Map::class.java)?.get("guild_id") as? String

    // ponytail: 429(호출 한도)는 예외로 끝난다. 큰 채널을 자주 가져오게 되면 retry_after를 따라 기다리기
    override fun messages(channel: String, after: Long): List<Map<String, Any?>> {
        @Suppress("UNCHECKED_CAST")
        return http.get().uri("/channels/{c}/messages?limit=100&after={a}", channel, after)
            .header("Authorization", "Bot $token")
            .retrieve()
            .body(List::class.java) as List<Map<String, Any?>>? ?: emptyList()
    }
}

/**
 * 디스코드 채널 기록을 팀로그 메시지로 바꾼다(슬랙과 같은 규칙).
 * - 사람이 쓴 일반 글과 답장만(봇, 입장·고정 알림 등 시스템 메시지는 뺌)
 * - 키 = sha256("discord" + 채널 + 메시지 id) 앞 16자리, 시각은 한국 시간 분 단위, seq는 그 분 안의 밀리초
 */
object DiscordFetch {
    // ponytail: 팀 시간대는 한국 고정(SlackFetch와 같음)
    private val ZONE = ZoneId.of("Asia/Seoul")
    private val KEEP_TYPES = setOf(0, 19) // 일반, 답장

    /** after 다음 메시지를 오래된 순으로. 다음 위치는 미래 시각이 아닌 것 중 가장 큰 id */
    fun history(api: DiscordApi, channel: String, after: Long?): Fetched<Long> {
        val raw = mutableListOf<Map<String, Any?>>()
        var cursor = after ?: 0L
        while (true) {
            val page = api.messages(channel, cursor)
            if (page.isEmpty()) break
            raw += page
            val max = page.maxOf { id(it) }
            if (max <= cursor) break // 빈 쪽이 올 때까지(쪽 크기를 가정하지 않는다)
            cursor = max
        }
        fun human(m: Map<String, Any?>) = (m["type"] as? Number)?.toInt() in KEEP_TYPES && (m["author"] as? Map<*, *>)?.let { it["bot"] != true } == true
        // 미래 시각 메시지와 그 뒤는 이번에 받지 않는다(위치를 그 앞에서 멈춰 나중에 다시 본다)
        val stop = raw.filter { isFuture(time(it)) }.minOfOrNull { id(it) }
        val present = raw.filter { stop == null || id(it) < stop }.distinctBy { id(it) }
        val kept = present.filter { human(it) && !(it["content"] as? String).isNullOrBlank() }.sortedBy { id(it) }

        val aliases = mutableMapOf<String, List<String>>()
        val out = kept.map { m ->
            val t = time(m)
            val all = names(m["author"] as Map<*, *>)
            val key = key(channel, id(m))
            aliases[key] = withAccount(all, "discord", (m["author"] as Map<*, *>)["id"]) // 이름이 바뀌어도 같은 사람: 사용자 ID도 함께
            KakaoMessage(all.first(), t.toString().take(16), t.second * 1000 + t.nano / 1_000_000, text(m), key)
        }
        // 본문이 빈 사람 글(투표·전달·첨부만 등)은 건너뛴 수로 알린다
        return Fetched(out, present.maxOfOrNull { id(it) }, aliases, skipped = present.count { human(it) && (it["content"] as? String).isNullOrBlank() })
    }

    private fun id(m: Map<String, Any?>) = (m["id"] as String).toLong()

    private fun time(m: Map<String, Any?>) = OffsetDateTime.parse(m["timestamp"] as String).atZoneSameInstant(ZONE).toLocalDateTime()

    /** 표시 이름, 사용자 이름(빼기 비교용으로 둘 다) */
    private fun names(u: Map<*, *>): List<String> =
        listOf(u["global_name"], u["username"]).mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }.distinct()
            .ifEmpty { listOf(u["id"].toString()) }

    fun key(channel: String, id: Long): String =
        MessageDigest.getInstance("SHA-256").digest("discord\u0001$channel\u0001$id".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(16)

    /** <@123>·<@!123>은 메시지에 딸린 mentions의 이름으로, <#123>·<@&123>·<:이모지:123>은 읽을 수 있게 */
    fun text(m: Map<String, Any?>): String {
        val names = (m["mentions"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.associate { it["id"].toString() to names(it).first() }.orEmpty()
        return Regex("<(@!?|#|@&|a?:\\w+:)(\\d+)>").replace(m["content"] as String) { r ->
            val (kind, id) = r.destructured
            when {
                kind.startsWith("@") && kind != "@&" -> "@" + (names[id] ?: id)
                kind == "#" -> "#채널"
                kind == "@&" -> "@역할"
                else -> kind.trim(':').substringAfter(':').let { ":$it:" }
            }
        }
    }
}
