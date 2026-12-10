package kr.teamlog.ingest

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
            .body(form).retrieve().body(Map::class.java) ?: throw IllegalStateException("슬랙 연결에 실패했어요")
        if (r["ok"] != true) throw IllegalStateException("슬랙 연결에 실패했어요. 다시 해 주세요")
        val team = r["team"] as? Map<*, *> ?: emptyMap<String, Any>()
        return SlackGrant(r["access_token"] as String, team["id"] as? String ?: "", team["name"] as? String ?: "")
    }
}

/** 토큰 암호화: AES-GCM, 키는 TEAMLOG_TOKEN_KEY(base64 32바이트). ponytail: 키 교체는 아직 없음(바꾸면 다시 설치), 필요하면 키 버전 칸 추가 */
class TokenBox(keyB64: String) {
    private val key = SecretKeySpec(Base64.getDecoder().decode(keyB64).also { require(it.size == 32) { "TEAMLOG_TOKEN_KEY는 32바이트여야 해요" } }, "AES")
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
) {
    /** 토큰으로 실제 API를 만든다(테스트에서 가짜로 바꾼다) */
    internal var slackApi: (String) -> SlackApi = { SlackWebApi(it) }
    internal var discordApi: (String) -> DiscordApi = { DiscordWebApi(it) }

    private val random = SecureRandom()
    val callback get() = "$baseUrl/api/slack/callback"
    private fun box() = tokenKey.takeIf { it.isNotBlank() }?.let { TokenBox(it) } ?: throw NotReady("슬랙 연결은 준비 중이에요")
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** 정리 담당이 누르는 '슬랙 연결': 슬랙 설치 화면 주소 */
    fun installUrl(teamId: Long, userId: Long): String {
        members.requireOrganizer(teamId, userId)
        if (clientId.isBlank() || clientSecret.isBlank()) throw NotReady("슬랙 연결은 준비 중이에요")
        box()
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { random.nextBytes(it) })
        db.sql("delete from oauth_state where expires_at < now()").update()
        db.sql("insert into oauth_state(state_hash, team_id, user_id, expires_at) values (?, ?, ?, now() + interval '10 minutes')").params(sha(state), teamId, userId).update()
        return org.springframework.web.util.UriComponentsBuilder.fromUriString("https://slack.com/oauth/v2/authorize")
            .queryParam("client_id", clientId).queryParam("scope", "channels:history,channels:read,groups:history,groups:read,users:read")
            .queryParam("redirect_uri", callback).queryParam("state", state).encode().build().toUriString()
    }

    /** 슬랙에서 돌아옴: state로 팀·사람을 찾고(한 번만) 토큰을 암호화해 저장. 돌려주는 값은 팀 id */
    fun finish(code: String, state: String): Long {
        val row = db.sql("delete from oauth_state where state_hash = ? returning team_id, user_id, expires_at > now()").param(sha(state))
            .query { rs, _ -> Triple(rs.getLong(1), rs.getLong(2), rs.getBoolean(3)) }.list().firstOrNull()
        if (row == null || !row.third) throw kr.teamlog.team.AccessDenied("연결 요청이 만료됐어요. 처음부터 다시 해 주세요")
        val (teamId, userId) = row
        val grant = oauth.exchange(code, callback) // 외부 호출은 트랜잭션 밖에서
        val sealed = box().seal(grant.token)
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            val me = members.requireOrganizer(teamId, userId) // 그사이 역할이 바뀌었으면 저장하지 않는다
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

    /** 슬랙 연결 끊기: 토큰을 지운다. ponytail: 슬랙 쪽 토큰 폐기(auth.revoke)는 안 함, 팀이 슬랙에서 앱을 지우면 됨 */
    @Transactional
    fun uninstall(teamId: Long, userId: Long) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, userId)
        db.sql("delete from slack_install where team_id = ?").param(teamId).update()
    }

    fun syncSlack(teamId: Long, userId: Long, channel: String): IngestResult? {
        members.requireApproved(teamId, userId)
        val sealed = db.sql("select token_enc from slack_install where team_id = ?").param(teamId).query(String::class.java).list().firstOrNull()
            ?: throw IllegalStateException("먼저 슬랙을 연결해 주세요")
        return ingest.syncSlack(teamId, userId, channel, slackApi(box().open(sealed)))
    }

    /** 디스코드는 서비스 봇 하나를 팀 서버에 초대해 쓴다 */
    fun syncDiscord(teamId: Long, userId: Long, channel: String): IngestResult? {
        if (discordToken.isBlank()) throw NotReady("디스코드 연결은 준비 중이에요")
        return ingest.syncDiscord(teamId, userId, channel, discordApi(discordToken))
    }
}
