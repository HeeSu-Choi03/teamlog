package kr.teamlog.ingest

import kr.teamlog.parser.KakaoMessage
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** 슬랙 Web API 호출 하나. 테스트에서는 가짜로 바꿔 끼운다 */
fun interface SlackApi {
    fun call(method: String, params: Map<String, String>): Map<String, Any?>
}

/** 슬랙이 ok=false로 답함. 메시지에는 슬랙 오류 코드만 넣는다(토큰·본문은 넣지 않음) */
class SlackError(val code: String) : RuntimeException(
    // R161: 다시 해도 안 되는 일은 무엇을 하면 되는지로(R149: 코드 자체는 화면에 안 보인다)
    when (code) {
        "not_in_channel", "channel_not_found" -> "팀로그 봇이 그 채널에 없어요. 슬랙 채널에 봇을 초대한 뒤 다시 해 주세요"
        "token_revoked", "invalid_auth", "account_inactive" -> "슬랙 연결이 끊겼어요. 팀 탭에서 슬랙을 다시 연결해 주세요"
        else -> "슬랙에서 답을 받지 못했어요. 잠시 뒤 다시 해 주세요"
    },
)

/** 외부 API가 멈춰도 가져오기가 끝없이 기다리지 않게: 연결 5초, 응답 30초 */
internal fun timeouts() = org.springframework.http.client.SimpleClientHttpRequestFactory().apply {
    setConnectTimeout(java.time.Duration.ofSeconds(5)); setReadTimeout(java.time.Duration.ofSeconds(30))
}

/** R161: 호출 한도(429)면 Retry-After(최대 30초)만큼 기다렸다 3번까지 다시. 그래도 안 되면 알아들을 수 있는 오류로 */
internal fun <T> withRetry(call: () -> T): T {
    repeat(3) {
        try { return call() } catch (e: org.springframework.web.client.HttpClientErrorException.TooManyRequests) {
            val wait = e.responseHeaders?.getFirst("Retry-After")?.toDoubleOrNull() ?: 5.0
            Thread.sleep((wait.coerceIn(1.0, 30.0) * 1000).toLong())
        }
    }
    try { return call() } catch (e: org.springframework.web.client.HttpClientErrorException.TooManyRequests) { throw SlackError("ratelimited") }
}

/** 지워졌거나 볼 수 없는 사용자: 그 사람 글은 건너뛰고 가져오기는 계속 */
private val GONE = setOf("user_not_found", "user_not_visible")

/** 봇 토큰으로 부르는 실제 API. 토큰은 호출하는 쪽이 저장소에서 꺼내 넘긴다 */
class SlackWebApi(private val token: String, baseUrl: String = "https://slack.com/api") : SlackApi {
    private val http = RestClient.builder().baseUrl(baseUrl.trimEnd('/')).requestFactory(timeouts()).build()

    override fun call(method: String, params: Map<String, String>): Map<String, Any?> = withRetry { send(method, params) }

    private fun send(method: String, params: Map<String, String>): Map<String, Any?> {
        val form = LinkedMultiValueMap<String, String>().apply { params.forEach { (k, v) -> add(k, v) } }
        @Suppress("UNCHECKED_CAST")
        val res = http.post().uri("/$method")
            .header("Authorization", "Bearer $token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .body(Map::class.java) as Map<String, Any?>? ?: throw SlackError("empty_response")
        if (res["ok"] != true) throw SlackError(res["error"]?.toString() ?: "unknown")
        return res
    }
}

/** 다른 이름 목록 끝에 'slack:U…' 꼴 ID를 붙인다. 이름이 그 꼴이면 가짜 계정이 되므로 이름 쪽에서는 뺀다 */
fun withAccount(names: List<String>, provider: String, id: Any?): List<String> {
    val clean = names.filterNot { n -> ACCOUNT_PREFIXES.any { n.trim().startsWith(it, ignoreCase = true) } }
    val ext = (id as? String)?.takeIf { it.isNotBlank() } ?: return clean
    return clean + "$provider:$ext"
}
val ACCOUNT_PREFIXES = listOf("slack:", "discord:")

/** 가져온 메시지, 메시지 키별 작성자의 다른 이름들(빼기 비교용), 다음에 이어 갈 위치 */
data class Fetched<P>(
    val messages: List<KakaoMessage>,
    val newest: P?,
    val aliases: Map<String, List<String>> = emptyMap(),
    val skipped: Int = 0, // 작성자를 알 수 없어 건너뛴 글
)

/** 내일보다 뒤 시각: 기기 시계·API 오류로 보고 가져오지 않는다(위치도 그 앞에서 멈춰 나중에 다시 본다) */
fun isFuture(at: java.time.LocalDateTime) = at.isAfter(java.time.LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(1))

/**
 * 채널 기록을 팀로그 메시지로 바꾼다.
 * - 사람이 쓴 글만(입장·봇·파일 알림 등 subtype은 뺌, 스레드에서 채널로도 보낸 답글은 넣음)
 * - 메시지 키 = sha256("slack" + 채널 + ts) 앞 16자리: 다시 가져와도 같은 키
 * - 시각은 한국 시간 분 단위(카톡과 같은 형식), seq는 그 분 안의 밀리초(가져올 때마다 같은 값)
 * - 작성자 이름을 못 읽으면 가져오기를 멈춘다: 사용자 ID로 저장하면 빼기 비교가 안 된다
 */
object SlackFetch {
    // ponytail: 팀 시간대는 한국 고정. 해외 팀이 생기면 team에 시간대 컬럼
    private val ZONE = ZoneId.of("Asia/Seoul")
    private val KEEP = setOf(null, "thread_broadcast", "me_message", "file_share") // R130: 파일을 붙여 쓴 글도 본문이 있으면 가져온다

    /** oldest 이후(그 ts는 빼고) 메시지를 오래된 순으로. 스레드 안 답글·수정·삭제는 아직 반영하지 않는다 */
    fun history(api: SlackApi, channel: String, oldest: String?): Fetched<String> {
        val raw = mutableListOf<Map<*, *>>()
        var cursor: String? = null
        do {
            val params = buildMap {
                put("channel", channel); put("limit", "200")
                oldest?.let { put("oldest", it) }
                cursor?.let { put("cursor", it) }
            }
            val res = api.call("conversations.history", params)
            (res["messages"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.let { raw += it }
            cursor = ((res["response_metadata"] as? Map<*, *>)?.get("next_cursor") as? String)?.takeIf { it.isNotEmpty() }
        } while (cursor != null)
        val present = raw.filter { it["ts"] is String && !isFuture(time(it["ts"] as String)) }

        // 이름 목록. 지워진·볼 수 없는 사용자는 null(그 사람 글은 넣지 않는다: 이름이 없으면 빼기를 맞출 수 없다).
        // 그 밖의 오류(연결·한도)는 가져오기를 멈춘다: 위치가 안 넘어가 다음에 다시 본다
        val names = mutableMapOf<String, List<String>?>()
        fun lookup(id: String): List<String>? = run {
            val u = try {
                api.call("users.info", mapOf("user" to id))["user"] as? Map<*, *>
            } catch (e: SlackError) {
                if (e.code in GONE) null else throw e
            }
            val p = u?.get("profile") as? Map<*, *>
            listOf(p?.get("display_name"), p?.get("real_name"), u?.get("name")).mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }.distinct()
                .ifEmpty { null }
        }
        fun names(id: String): List<String>? = if (id in names) names[id] else lookup(id).also { names[id] = it } // 못 찾은 사람(null)도 한 번만 묻는다

        // 사람 글만: 새 방식 슬랙 앱 봇 글은 subtype 없이 bot_id를 단다
        val kept = present.filter { it["subtype"] in KEEP && it["bot_id"] == null && it["user"] is String && !(it["text"] as? String).isNullOrBlank() }
            .sortedBy { (it["ts"] as String).toBigDecimal() }
        val aliases = mutableMapOf<String, List<String>>()
        val out = kept.mapNotNull { m ->
            val ts = m["ts"] as String
            val t = time(ts)
            val all = names(m["user"] as String) ?: return@mapNotNull null
            val key = key(channel, ts)
            aliases[key] = withAccount(all, "slack", m["user"]) // 이름이 바뀌어도 같은 사람: 사용자 ID도 함께
            KakaoMessage(all.first(), t.toString().take(16), t.second * 1000 + t.nano / 1_000_000, text(m["text"] as String) { names(it)?.first() ?: "알 수 없음" }, key)
        }
        return Fetched(out, present.map { it["ts"] as String }.maxByOrNull { it.toBigDecimal() }, aliases, skipped = kept.size - out.size)
    }

    private fun time(ts: String): java.time.LocalDateTime {
        val (sec, frac) = ts.split('.').let { it[0].toLong() to (it.getOrNull(1) ?: "0") }
        val nanos = frac.padEnd(9, '0').take(9).toLong()
        return LocalDateTime.ofInstant(Instant.ofEpochSecond(sec, nanos), ZONE)
    }

    fun toAt(ts: String): String = time(ts).toString().take(16)

    fun key(channel: String, ts: String): String =
        MessageDigest.getInstance("SHA-256").digest("slack\u0001$channel\u0001$ts".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(16)

    /** 슬랙 표기(<@U1>, <url|글>, <!here>, <!date^…|대체 글>, &amp;)를 읽을 수 있는 글로 */
    fun text(s: String, name: (String) -> String): String =
        Regex("<([^>]*)>").replace(s) { mr ->
            val inner = mr.groupValues[1]
            when {
                inner.startsWith("@") -> "@" + name(inner.drop(1).substringBefore('|'))
                inner.startsWith("#") -> "#" + inner.substringAfter('|', inner.drop(1))
                '|' in inner -> inner.substringAfter('|')
                inner.startsWith("!") -> "@" + inner.drop(1).substringBefore('^')
                else -> inner
            }
        }.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}
