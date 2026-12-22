package kr.teamlog.notice

import kr.teamlog.auth.NotReady
import kr.teamlog.team.MembershipService
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId

/** 구독을 받는 푸시 서버(브라우저 회사들). 이 밖의 주소로는 서버가 요청을 보내지 않는다(SSRF 막기) */
private val PUSH_HOSTS = listOf("fcm.googleapis.com", ".push.services.mozilla.com", ".notify.windows.com", "web.push.apple.com", ".push.apple.com")
fun pushHostOk(host: String?) = host != null && PUSH_HOSTS.any { if (it.startsWith(".")) host.endsWith(it) else host == it }

/** 푸시로 끌 수 있는 알림 종류(화면 설정과 같은 이름) */
val PUSH_KINDS = setOf("JOIN_REQUEST", "JOINED", "SUMMARIZED", "PROPOSED", "CONFIRMED", "UNCONFIRMED", "RECHECK", "DUE_SOON") // R151: 확인 풀림도 끌 수 있게

data class PushPrefs(val ready: Boolean, val publicKey: String?, val off: List<String>, val quiet: Boolean, val teams: List<PushTeam>)
data class PushTeam(val id: Long, val name: String, val muted: Boolean)

@Service
class PushService(
    private val db: JdbcClient,
    private val members: MembershipService,
    @Value("\${TEAMLOG_VAPID_PUBLIC:}") private val publicKey: String,
    @Value("\${TEAMLOG_VAPID_PRIVATE:}") private val privateKey: String,
    @Value("\${TEAMLOG_VAPID_SUBJECT:mailto:push@teamlog.test}") private val subject: String,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val json = tools.jackson.databind.json.JsonMapper()
    fun ready() = publicKey.isNotBlank() && privateKey.isNotBlank()

    fun subscribe(userId: Long, endpoint: String, p256dh: String, auth: String) {
        if (!ready()) throw NotReady("푸시 알림은 준비 중이에요")
        val u = runCatching { URI(endpoint) }.getOrNull()
        require(u != null && u.scheme == "https" && u.port in listOf(-1, 443) && pushHostOk(u.host) && endpoint.length <= 1000) { "이 기기에서는 알림을 켤 수 없어요" }
        require(runCatching { WebPush.publicKey(WebPush.unb64(p256dh)) }.isSuccess && runCatching { WebPush.unb64(auth).size == 16 }.getOrDefault(false) &&
            // 곡선 밖 점처럼 키 형식만 맞는 값은 실제로 암호화해 봐야 걸러진다
            runCatching { WebPush.encrypt(ByteArray(1), WebPush.unb64(p256dh), WebPush.unb64(auth)) }.isSuccess) { "구독 키가 맞지 않아요" }
        // 같은 기기(endpoint)를 다른 계정이 다시 구독하면 그 계정으로 옮긴다
        // R74: 탈퇴와 겹쳐도 지워진 계정으로 구독이 남지 않게(탈퇴는 app_user를 지운다)
        db.sql(
            """insert into push_subscription(user_id, endpoint, p256dh, auth) select ?, ?, ?, ? where exists (select 1 from app_user where id = ? and deleted_at is null for share)
               on conflict (endpoint) do update set user_id = excluded.user_id, p256dh = excluded.p256dh, auth = excluded.auth, created_at = now()""",
        ).params(userId, endpoint, p256dh, auth, userId).update().let { check(it == 1) { "계정을 찾지 못했어요. 다시 로그인해 주세요" } }
        // 한 사람 기기는 10대까지(오래 전에 등록한 것부터 지움, 다시 등록하면 새로 등록한 것으로)
        db.sql("delete from push_subscription where user_id = ? and id not in (select id from push_subscription where user_id = ? order by created_at desc, id desc limit 10)").params(userId, userId).update()
    }

    /** 이 기기 구독이 이 계정으로 서버에 있는지(브라우저 구독만 남은 경우를 가린다) */
    fun registered(userId: Long, endpoint: String): Boolean =
        db.sql("select count(*) from push_subscription where user_id = ? and endpoint = ?").params(userId, endpoint).query(Long::class.java).single() > 0

    fun unsubscribe(userId: Long, endpoint: String) {
        db.sql("delete from push_subscription where user_id = ? and endpoint = ?").params(userId, endpoint).update()
    }

    fun prefs(userId: Long): PushPrefs {
        val (off, quiet) = db.sql("select push_off, push_quiet from app_user where id = ?").param(userId).query { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            (rs.getArray(1).array as Array<String>).toList() to rs.getBoolean(2)
        }.single()
        val teams = db.sql(
            """select t.id, t.name, m.push_muted from team_member m join team t on t.id = m.team_id
               where m.user_id = ? and m.status = 'APPROVED' order by t.id""",
        ).param(userId).query { rs, _ -> PushTeam(rs.getLong(1), rs.getString(2), rs.getBoolean(3)) }.list()
        return PushPrefs(ready(), publicKey.ifBlank { null }, off, quiet, teams)
    }

    fun setPrefs(userId: Long, off: List<String>, quiet: Boolean) {
        require(off.all { it in PUSH_KINDS }) { "모르는 알림 종류예요" }
        db.sql("update app_user set push_off = ?, push_quiet = ? where id = ?").params(off.distinct().toTypedArray(), quiet, userId).update()
    }

    fun mute(teamId: Long, userId: Long, muted: Boolean) {
        val me = members.requireApproved(teamId, userId)
        db.sql("update team_member set push_muted = ? where id = ?").params(muted, me.id).update()
    }

    /**
     * 새 알림을 받는 사람의 기기로 보낸다(알림을 만든 트랜잭션 밖에서, 몇 초 늦게).
     * 받는 사람은 알림 목록과 같은 규칙 + 종류·팀 끄기 + 조용한 시간(23~8시, 미루지 않고 건너뜀).
     * ponytail: 한 서버 기준. 서버가 여럿이면 for update skip locked가 나눠 갖는다
     */
    @Scheduled(fixedDelay = 20_000)
    fun flush() {
        if (!ready()) return
        val ids = db.sql(
            """update notice set pushed = true where id in (
                 select id from notice where not pushed order by id limit 100 for update skip locked)
               returning id, created_at > now() - interval '10 minutes'""",
        ).query { rs, _ -> rs.getLong(1) to rs.getBoolean(2) }.list().filter { it.second }.map { it.first }
        val quiet = LocalTime.now(ZoneId.of("Asia/Seoul")).let { it.hour >= 23 || it.hour < 8 }
        // 한 번만 보내고 실패는 버린다(늦은 알림은 의미 없음). 이유는 남긴다
        for (id in ids) runCatching { send(id, quiet) }.onFailure { log.warn("푸시 보내기 실패 notice={}: {}", id, it.javaClass.simpleName) }
    }

    data class Sub(val id: Long, val endpoint: String, val p256dh: String, val auth: String)

    private fun send(noticeId: Long, quiet: Boolean) {
        val msg = message(noticeId) ?: return
        val subs = targets(noticeId, quiet)
        val payload = json.writeValueAsString(msg).toByteArray()
        val pubRaw = WebPush.unb64(publicKey)
        val priv = WebPush.privateKey(WebPush.unb64(privateKey))
        // 기기들에 한꺼번에 보내고 다 끝날 때까지만 기다린다(한 곳이 느려도 5초)
        // 구독 하나가 실패해도(키·주소 이상) 다른 기기에는 보낸다
        subs.filter { pushHostOk(runCatching { URI(it.endpoint).host }.getOrNull()) }.mapNotNull { s -> runCatching {
            val req = HttpRequest.newBuilder(URI(s.endpoint)).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/octet-stream").header("Content-Encoding", "aes128gcm")
                .header("TTL", "600").header("Urgency", "normal") // 10분 안에 못 받으면 버린다(늦은 알림은 의미 없음)
                .header("Authorization", WebPush.vapid(s.endpoint, pubRaw, priv, subject))
                .POST(HttpRequest.BodyPublishers.ofByteArray(WebPush.encrypt(payload, WebPush.unb64(s.p256dh), WebPush.unb64(s.auth))))
                .build()
            http.sendAsync(req, HttpResponse.BodyHandlers.discarding()).thenApply { s.id to it.statusCode() }.exceptionally { s.id to 0 }
        }.onFailure { log.warn("푸시 구독 하나 건너뜀 sub={}: {}", s.id, it.javaClass.simpleName) }.getOrNull() }.forEach { f ->
            val (id, code) = f.join()
            if (code !in 200..299 && code != 404 && code != 410) log.warn("푸시 서버 응답 sub={} status={}", id, code)
            if (code in setOf(401, 403, 404, 410)) db.sql("delete from push_subscription where id = ?").param(id).update() // 기기가 구독을 끊었거나 키가 바뀌었다(R151: 401·403도 죽은 구독)
        }
    }

    /** R86: 글자(코드 포인트) 단위로 자른다(이모지를 반으로 자르지 않게) */
    private fun cut(s: String, n: Int) = if (s.codePointCount(0, s.length) <= n) s else s.substring(0, s.offsetByCodePoints(0, n))

    /** 이 알림을 푸시로 받을 기기들 */
    fun targets(noticeId: Long, quiet: Boolean): List<Sub> = db.sql(
            """select s.id, s.endpoint, s.p256dh, s.auth
               from notice n
               join team t on t.id = n.team_id and (t.deletion_scheduled_at is null or n.kind = 'DELETION')
               join team_member m on m.team_id = n.team_id and m.status = 'APPROVED' and not m.push_muted
               join app_user u on u.id = m.user_id and u.deleted_at is null
               join push_subscription s on s.user_id = u.id
               where n.id = ?
                 and n.created_at >= coalesce(m.decided_at, m.requested_at)
                 and (n.kind <> 'JOIN_REQUEST' or m.role = 'ORGANIZER' or (select anyone_approves from team where id = m.team_id))
                 -- 정리 끝은 올린 사람에게만(시안 '내가 올린 것만'), 나머지는 한 사람·대상이 된 사람을 뺀다
                 and (case when n.kind = 'SUMMARIZED' then n.actor_id = m.id when n.kind in $TO_OWNER then n.member_id = m.id
                           else n.actor_id is distinct from m.id and n.member_id is distinct from m.id end)
                 and not (n.kind = any(u.push_off))
                 and not (? and u.push_quiet and n.kind <> 'DELETION')""", // R86: 삭제 예약은 조용한 시간에도(놓치면 다시 안 옴)
        ).params(noticeId, quiet).query { rs, _ -> Sub(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)) }.list()

    /** 푸시 제목·내용·누르면 갈 곳. 이름은 지금 승인됐거나 기다리는 사람만(알림 목록과 같게) */
    fun message(noticeId: Long): Map<String, String>? = db.sql(
        """select n.team_id, t.name, n.kind, case when w.status in ('APPROVED', 'PENDING') then coalesce(w.chat_name, w.written_name) end,
                  n.decision_id, d.topic, n.value, n.decisions, n.todos, d.status = 'DISMISSED'
           from notice n join team t on t.id = n.team_id
           left join team_member w on w.id = n.member_id left join decision d on d.id = n.decision_id
           where n.id = ?""",
    ).param(noticeId).query { rs, _ ->
        // R80: '결정이 아니에요'로 뺀 결정은 목록처럼 푸시에도 주제·값을 싣지 않는다
        if (rs.getBoolean(10) && rs.getString(3) in setOf("PROPOSED", "CONFIRMED", "UNCONFIRMED", "RECHECK")) return@query null
        val t = rs.getLong(1); val did = rs.getObject(5) as Long?
        val (body, url) = when (rs.getString(3)) {
            // R86: 잠금 화면에 뜨므로 사람 이름·결정 값·할 일 내용은 싣지 않는다(앱을 열면 목록에 다 있음)
            "JOIN_REQUEST" -> "승인 요청이 왔어요" to "/teams/$t/team?s=members"
            "JOINED" -> "새 팀원이 들어왔어요" to "/teams/$t/team?s=members"
            "SUMMARIZED" -> "정리가 끝났어요. 결정 ${rs.getInt(8)}개, 할 일 ${rs.getInt(9)}개" to "/teams/$t"
            "PROPOSED" -> "확인된 결정과 다른 말이 나왔어요" to (did?.let { "/teams/$t/d/$it" } ?: "/teams/$t")
            "CONFIRMED" -> "결정이 확인됐어요" to (did?.let { "/teams/$t/d/$it" } ?: "/teams/$t")
            "UNCONFIRMED" -> "확인된 결정의 확인이 풀렸어요" to (did?.let { "/teams/$t/d/$it" } ?: "/teams/$t")
            "RECHECK" -> "다시 확인할 할 일이 있어요" to "/teams/$t/todos"
            "DUE_SOON" -> "내일 마감인 할 일이 있어요" to "/teams/$t/todos"
            "PURGE_SOON" -> "30일 안에 팀 기록이 지워져요" to "/teams/$t/team"
            "DELETION" -> (if (rs.getString(7) == "CANCELED") "팀 삭제 예약이 취소됐어요" else "팀 삭제가 예약됐어요") to "/teams/$t/team"
            else -> return@query null
        }
        mapOf("title" to cut(rs.getString(2), 60), "body" to cut(body, 200), "url" to url) // 암호화 한도(3800바이트) 안에
    }.list().firstOrNull()
}
