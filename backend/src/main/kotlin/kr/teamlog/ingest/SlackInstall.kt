package kr.teamlog.ingest

import kr.teamlog.team.requireOpen
import kr.teamlog.auth.NotReady
import kr.teamlog.ledger.lockTeam
import kr.teamlog.team.MembershipService
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class SlackGrant(val token: String, val workspaceId: String, val workspace: String)

/** 슬랙 설치 코드 → 봇 토큰 */
fun interface SlackOAuth { fun exchange(code: String, redirectUri: String): SlackGrant }

class SlackOAuthApi(private val clientId: String, private val secret: String) : SlackOAuth {
    private val http = RestClient.builder().requestFactory(timeouts()).build()
    override fun exchange(code: String, redirectUri: String): SlackGrant {
        val form = LinkedMultiValueMap<String, String>().apply { add("client_id", clientId); add("client_secret", secret); add("code", code); add("redirect_uri", redirectUri) }
        val r = http.post().uri("https://slack.com/api/oauth.v2.access").contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
            .body(form).retrieve().body(Map::class.java) ?: throw IllegalStateException("슬랙에 연결하지 못했어요. 잠시 뒤 다시 해 주세요")
        if (r["ok"] != true) throw IllegalStateException("슬랙에 연결하지 못했어요. 잠시 뒤 다시 해 주세요")
        val team = r["team"] as? Map<*, *> ?: emptyMap<String, Any>()
        return SlackGrant(r["access_token"] as String, team["id"] as? String ?: "", team["name"] as? String ?: "")
    }
}

/** 디스코드 봇 초대 코드 → 초대된 서버 id(토큰 응답의 guild.id: 주소창의 guild_id는 꾸밀 수 있어 믿지 않는다) */
fun interface DiscordOAuth { fun guild(code: String, redirectUri: String): String }

class DiscordOAuthApi(private val clientId: String, private val secret: String) : DiscordOAuth {
    private val http = RestClient.builder().requestFactory(timeouts()).build()
    override fun guild(code: String, redirectUri: String): String {
        val form = LinkedMultiValueMap<String, String>().apply { add("client_id", clientId); add("client_secret", secret); add("grant_type", "authorization_code"); add("code", code); add("redirect_uri", redirectUri) }
        val r = http.post().uri("https://discord.com/api/v10/oauth2/token").contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
            .body(form).retrieve().body(Map::class.java) ?: throw IllegalStateException("디스코드에 연결하지 못했어요. 잠시 뒤 다시 해 주세요")
        return ((r["guild"] as? Map<*, *>)?.get("id") as? String) ?: throw IllegalStateException("디스코드에 연결하지 못했어요. 잠시 뒤 다시 해 주세요")
    }
}

/** 토큰 암호화: AES-GCM, 키는 TEAMLOG_TOKEN_KEY(base64 32바이트). ponytail: 키 교체는 아직 없음(바꾸면 다시 설치), 필요하면 키 버전 칸 추가 */
class TokenBox(keyB64: String) {
    // 설정 오류는 화면에 설정 이름을 보이지 않고 준비 중(503)으로
    private val key = SecretKeySpec(runCatching { Base64.getDecoder().decode(keyB64) }.getOrNull()?.takeIf { it.size == 32 } ?: throw NotReady("연결은 준비 중이에요"), "AES")
    private val random = SecureRandom()
    fun seal(plain: String): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plain.toByteArray()))
    }
    fun open(sealed: String): String {
        val all = Base64.getDecoder().decode(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, all.copyOfRange(0, 12))) }
        return String(c.doFinal(all.copyOfRange(12, all.size)))
    }
}

@org.springframework.context.annotation.Configuration
class SlackBeans {
    @org.springframework.context.annotation.Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
    fun slackOAuth(@Value("\${SLACK_CLIENT_ID:}") id: String, @Value("\${SLACK_CLIENT_SECRET:}") secret: String): SlackOAuth = SlackOAuthApi(id, secret)

    @org.springframework.context.annotation.Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
    fun discordOAuth(@Value("\${DISCORD_CLIENT_ID:}") id: String, @Value("\${DISCORD_CLIENT_SECRET:}") secret: String): DiscordOAuth = DiscordOAuthApi(id, secret)
}

@Service
class SlackInstallService(
    private val db: JdbcClient,
    private val members: MembershipService,
    private val ingest: IngestService,
    private val tx: org.springframework.transaction.support.TransactionTemplate,
    @Value("\${SLACK_CLIENT_ID:}") private val clientId: String,
    @Value("\${SLACK_CLIENT_SECRET:}") private val clientSecret: String,
    @Value("\${TEAMLOG_TOKEN_KEY:}") private val tokenKey: String,
    @Value("\${DISCORD_BOT_TOKEN:}") private val discordToken: String,
    @Value("\${teamlog.base-url:http://localhost:8080}") private val baseUrl: String,
    private val oauth: SlackOAuth,
    private val discordOAuth: DiscordOAuth,
    @Value("\${DISCORD_CLIENT_ID:}") private val discordClientId: String,
) {
    /** 토큰으로 실제 API를 만든다(테스트에서 가짜로 바꾼다) */
    internal var slackApi: (String) -> SlackApi = { SlackWebApi(it) }
    internal var discordApi: (String) -> DiscordApi = { DiscordWebApi(it) }

    private val random = SecureRandom()
    val callback get() = "$baseUrl/api/slack/callback"
    val discordCallback get() = "$baseUrl/api/discord/callback"

    private fun newState(teamId: Long, userId: Long, kind: String): String {
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { random.nextBytes(it) })
        db.sql("delete from oauth_state where expires_at < now()").update()
        db.sql("insert into oauth_state(state_hash, team_id, user_id, kind, expires_at) values (?, ?, ?, ?, now() + interval '10 minutes')").params(sha(state), teamId, userId, kind).update()
        return state
    }

    /** state를 한 번만 꺼낸다. 누른 사람(로그인)이 설치를 시작한 사람과 같아야: 링크를 남에게 보내 남의 워크스페이스·서버를 붙이지 못하게 */
    private fun takeState(state: String, kind: String, clicker: Long?): Pair<Long, Long> {
        val row = db.sql("delete from oauth_state where state_hash = ? and kind = ? returning team_id, user_id, expires_at > now()").params(sha(state), kind)
            .query { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getBoolean(3)) }.list().firstOrNull()
        if (row == null || !row.third || clicker != row.second) throw kr.teamlog.team.AccessDenied("연결 요청이 만료됐어요. 처음부터 다시 해 주세요")
        return row.first to row.second
    }

    private fun requireConnected(table: String, teamId: Long, channel: String) {
        val n = db.sql("select count(*) from $table where team_id = ? and channel_id = ?").params(teamId, channel).query(Long::class.java).single()
        if (n == 0L) throw kr.teamlog.team.AccessDenied("팀에 연결된 채널이 아니에요")
    }

    /** 가져오기는 채널마다 1분에 한 번(외부 호출 한도·남용) */
    private fun gate(teamId: Long, kind: String, channel: String) {
        val n = db.sql("""insert into sync_gate(team_id, kind, channel_id, last_at) values (?, ?, ?, now())
                          on conflict (team_id, kind, channel_id) do update set last_at = now() where sync_gate.last_at < now() - interval '1 minute'""")
            .params(teamId, kind, channel).update()
        check(n == 1) { "방금 가져왔어요. 1분 뒤에 다시 해 주세요" }
    }
    private fun box() = tokenKey.takeIf { it.isNotBlank() }?.let { TokenBox(it) } ?: throw NotReady("슬랙 연결은 준비 중이에요")
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** 정리 담당이 누르는 '슬랙 연결': 슬랙 설치 화면 주소 */
    fun installUrl(teamId: Long, userId: Long): String {
        members.requireOrganizer(teamId, userId)
        db.requireOpen(teamId)
        if (clientId.isBlank() || clientSecret.isBlank()) throw NotReady("슬랙 연결은 준비 중이에요")
        box()
        val state = newState(teamId, userId, "slack")
        return org.springframework.web.util.UriComponentsBuilder.fromUriString("https://slack.com/oauth/v2/authorize")
            .queryParam("client_id", clientId).queryParam("scope", "channels:history,channels:read,groups:history,groups:read,users:read")
            .queryParam("redirect_uri", callback).queryParam("state", state).encode().build().toUriString()
    }

    /** 슬랙에서 돌아옴: state로 팀·사람을 찾고(한 번만) 토큰을 암호화해 저장. 돌려주는 값은 팀 id */
    fun finish(code: String, state: String, clicker: Long?): Long {
        val (teamId, userId) = takeState(state, "slack", clicker)
        val box = box() // 키 문제는 토큰을 받기 전에
        val grant = oauth.exchange(code, callback) // 외부 호출은 트랜잭션 밖에서
        val sealed = box.seal(grant.token)
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            val me = members.requireOrganizer(teamId, userId) // 그사이 역할이 바뀌었으면 저장하지 않는다
            db.requireOpen(teamId) // 설치하는 사이 끝났거나 삭제가 예약됐으면 저장하지 않는다
            // 다른 워크스페이스로 바꾸면 예전 채널 연결·위치는 의미가 없다: 지운다(가져온 대화는 남음)
            val before = db.sql("select workspace_id from slack_install where team_id = ?").param(teamId).query(String::class.java).list().firstOrNull()
            if (before != null && before != grant.workspaceId) db.sql("delete from slack_channel where team_id = ?").param(teamId).update()
            db.sql("""insert into slack_install(team_id, workspace_id, workspace, token_enc, installed_by) values (?, ?, ?, ?, ?)
                      on conflict (team_id) do update set workspace_id = excluded.workspace_id, workspace = excluded.workspace,
                      token_enc = excluded.token_enc, installed_by = excluded.installed_by, created_at = now()""")
                .params(teamId, grant.workspaceId, grant.workspace, sealed, me.id).update()
        }
        return teamId
    }

    fun workspace(teamId: Long, userId: Long): String? {
        members.requireApproved(teamId, userId)
        return db.sql("select workspace from slack_install where team_id = ?").param(teamId).query(String::class.java).list().firstOrNull()
    }

    /** R98: 디스코드 봇을 이 팀 서버에 초대했는지(연결 상태 표시용) */
    fun discordConnected(teamId: Long, userId: Long): Boolean {
        members.requireApproved(teamId, userId)
        return db.sql("select exists(select 1 from discord_install where team_id = ?)").param(teamId).query(Boolean::class.java).single()
    }

    /** 슬랙 연결 끊기: 토큰을 지운다. ponytail: 슬랙 쪽 토큰 폐기(auth.revoke)는 안 함, 팀이 슬랙에서 앱을 지우면 됨 */
    @Transactional
    fun uninstall(teamId: Long, userId: Long) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, userId)
        db.sql("delete from slack_install where team_id = ?").param(teamId).update()
        db.sql("delete from slack_channel where team_id = ?").param(teamId).update()
    }

    /** R177: 디스코드 연결 끊기(슬랙과 같게). 봇을 서버에서 내보내는 일은 디스코드에서 한다 */
    @Transactional
    fun discordUninstall(teamId: Long, userId: Long) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, userId)
        db.sql("delete from discord_install where team_id = ?").param(teamId).update()
        db.sql("delete from discord_channel where team_id = ?").param(teamId).update()
    }

    /** 정리 담당이 누르는 '디스코드 연결': 서비스 봇을 팀 서버에 초대하는 주소(읽기 권한만) */
    fun discordInstallUrl(teamId: Long, userId: Long): String {
        members.requireOrganizer(teamId, userId)
        db.requireOpen(teamId)
        if (discordClientId.isBlank() || discordToken.isBlank()) throw NotReady("디스코드 연결은 준비 중이에요")
        val state = newState(teamId, userId, "discord")
        // 권한: 채널 보기(1<<10) + 메시지 기록 읽기(1<<16)
        return org.springframework.web.util.UriComponentsBuilder.fromUriString("https://discord.com/oauth2/authorize")
            .queryParam("client_id", discordClientId).queryParam("scope", "bot").queryParam("permissions", (1L shl 10) or (1L shl 16))
            .queryParam("response_type", "code").queryParam("redirect_uri", discordCallback).queryParam("state", state).encode().build().toUriString()
    }

    fun discordFinish(code: String, state: String, clicker: Long?): Long {
        val (teamId, userId) = takeState(state, "discord", clicker)
        val guild = discordOAuth.guild(code, discordCallback)
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            members.requireOrganizer(teamId, userId)
            db.requireOpen(teamId)
            val before = db.sql("select guild_id from discord_install where team_id = ?").param(teamId).query(String::class.java).list().firstOrNull()
            if (before != null && before != guild) db.sql("delete from discord_channel where team_id = ?").param(teamId).update()
            db.sql("insert into discord_install(team_id, guild_id) values (?, ?) on conflict (team_id) do update set guild_id = excluded.guild_id, created_at = now()").params(teamId, guild).update()
        }
        return teamId
    }

    fun syncSlack(teamId: Long, userId: Long, channel: String, consent: String?): IngestResult? {
        members.requireApproved(teamId, userId)
        val sealed = db.sql("select token_enc from slack_install where team_id = ?").param(teamId).query(String::class.java).list().firstOrNull()
            ?: throw IllegalStateException("먼저 슬랙을 연결해 주세요")
        requireConnected("slack_channel", teamId, channel) // 연결 안 된 아무 문자열로 한도 행을 만들지 않게
        ingest.requireConsent(teamId, userId, consent, chat = true) // R161: 카톡처럼 동의 두 가지와 알린 지 6시간(R130)
        gate(teamId, "SLACK", channel)
        return ingest.syncSlack(teamId, userId, channel, slackApi(box().open(sealed)))?.also { db.sql("update source set consent = ? where id = ?").params(UPLOAD_CONSENT, it.sourceId).update() }
    }

    /** 디스코드는 서비스 봇 하나를 팀 서버에 초대해 쓴다 */
    fun syncDiscord(teamId: Long, userId: Long, channel: String, consent: String?): IngestResult? {
        if (discordToken.isBlank()) throw NotReady("디스코드 연결은 준비 중이에요")
        members.requireApproved(teamId, userId)
        val guild = db.sql("select guild_id from discord_install where team_id = ?").param(teamId).query(String::class.java).list().firstOrNull()
            ?: throw IllegalStateException("먼저 디스코드 봇을 팀 서버에 초대해 주세요")
        requireConnected("discord_channel", teamId, channel) // 연결된 채널만 외부 API를 부른다(봇 한도는 모든 팀 공용)
        ingest.requireConsent(teamId, userId, consent, chat = true) // R161
        gate(teamId, "DISCORD", channel) // R93: 한도를 먼저(채널 확인도 디스코드 호출이라 공용 봇 한도를 쓴다)
        val api = discordApi(discordToken)
        // 봇 하나를 모든 팀이 같이 쓴다: 이 팀이 초대한 서버의 채널만
        if (api.guildOf(channel) != guild) throw kr.teamlog.team.AccessDenied("이 팀이 연결한 디스코드 서버의 채널이 아니에요")
        return ingest.syncDiscord(teamId, userId, channel, api)?.also { db.sql("update source set consent = ? where id = ?").params(UPLOAD_CONSENT, it.sourceId).update() }
    }
}
