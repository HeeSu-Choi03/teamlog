package kr.teamlog.ingest

import kr.teamlog.team.MembershipService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

@SpringBootTest(properties = ["DISCORD_BOT_TOKEN=bot", "DISCORD_CLIENT_ID=dcid", "SLACK_CLIENT_ID=cid", "SLACK_CLIENT_SECRET=sec", "TEAMLOG_TOKEN_KEY=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="])
@Testcontainers
class SlackInstallTest {
    companion object {
        @Container @ServiceConnection @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
        @Volatile var workspaceId = "T1" // 가짜 슬랙/디스코드가 돌려줄 워크스페이스·서버(테스트가 바꾸고 되돌린다)
        @Volatile var guildId = "G1"
    }

    @TestConfiguration
    class Fakes {
        @Bean fun oauth() = SlackOAuth { code, _ -> SlackGrant("xoxb-$code", workspaceId, "우리 워크스페이스") }
        @Bean @org.springframework.context.annotation.Primary fun discord() = DiscordOAuth { _, _ -> guildId }
    }

    @Autowired lateinit var slack: SlackInstallService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient
    @Autowired lateinit var ingest: IngestService

    @Test
    fun `설치하면 토큰을 암호화해 저장하고, state는 한 번만, 가져오기는 그 토큰으로`() {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("s${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4)).also { noticed(it) }
        val url = slack.installUrl(team, me)
        val state = Regex("state=([^&]+)").find(url)!!.groupValues[1]
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.finish("abc", state, me + 999) } // 링크를 받은 다른 사람은 안 됨(state도 소진)
        val state2 = Regex("state=([^&]+)").find(slack.installUrl(team, me))!!.groupValues[1]
        assertEquals(team, slack.finish("abc", state2, me))
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.finish("abc", state2, me) } // 같은 state 다시는 안 됨
        val sealed = db.sql("select token_enc from slack_install where team_id = ?").param(team).query(String::class.java).single()
        assertNotEquals("xoxb-abc", sealed)
        assertEquals("우리 워크스페이스", slack.workspace(team, me))
        var used: String? = null
        slack.slackApi = { t -> used = t; SlackApi { _, _ -> mapOf("ok" to true, "messages" to emptyList<Any>(), "has_more" to false) } }
        // R92: 연결하지 않은 채널은 밖에 묻지 않고, 한도 행도 만들지 않는다
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.syncSlack(team, me, "C9", UPLOAD_CONSENT) }
        assertEquals(null, used)
        assertEquals(0L, count("select count(*) from sync_gate where team_id = ?", team))
        db.sql("insert into slack_channel(team_id, channel_id) values (?, 'C1')").param(team).update()
        assertFailsWith<IllegalArgumentException> { slack.syncSlack(team, me, "C1", null) } // R161: 동의 없이는 가져오지 않는다
        slack.syncSlack(team, me, "C1", UPLOAD_CONSENT)
        assertEquals("xoxb-abc", used)
        assertFailsWith<IllegalStateException> { slack.syncSlack(team, me, "C1", UPLOAD_CONSENT) } // 1분에 한 번
        slack.uninstall(team, me)
        assertFailsWith<IllegalStateException> { slack.syncSlack(team, me, "C1", UPLOAD_CONSENT) }
    }

    @Test
    fun `디스코드는 이 팀이 초대한 서버의 채널만 가져온다`() {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("g${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4)).also { noticed(it) }
        assertEquals(false, slack.discordConnected(team, me)) // R98: 연결 상태
        db.sql("insert into discord_install(team_id, guild_id) values (?, 'G1')").param(team).update()
        assertEquals(true, slack.discordConnected(team, me))
        val outsider = db.sql("insert into app_user(email, display_name) values (?, 'x') returning id").param("o${System.nanoTime()}@ex.test").query(Long::class.java).single()
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { slack.discordConnected(team, outsider) }
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { slack.discordUninstall(team, outsider) } // R177: 끊기
        slack.discordUninstall(team, me)
        assertEquals(false, slack.discordConnected(team, me))
        db.sql("insert into discord_install(team_id, guild_id) values (?, 'G1')").param(team).update()
        db.sql("insert into discord_channel(team_id, channel_id) values (?, '523456789012345678'), (?, '623456789012345678')").params(team, team).update()
        slack.discordApi = { _ -> object : DiscordApi {
            override fun messages(channel: String, after: Long) = emptyList<Map<String, Any?>>()
            override fun canReadContent() = true
            override fun guildOf(channel: String) = if (channel == "523456789012345678") "G1" else "OTHER"
        } }
        slack.syncDiscord(team, me, "523456789012345678", UPLOAD_CONSENT)
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.syncDiscord(team, me, "623456789012345678", UPLOAD_CONSENT) }
    }

    private fun organizerTeam(): Pair<Long, Long> {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("f${System.nanoTime()}@ex.test").query(Long::class.java).single()
        return members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4)).also { noticed(it) } to me
    }
    private fun stateOf(url: String) = Regex("state=([^&]+)").find(url)!!.groupValues[1]
    private fun count(sql: String, team: Long) = db.sql(sql).param(team).query(Long::class.java).single()

    @Test
    fun `OAuth는 시작한 사람만, 10분 안에, 한 번만 끝낼 수 있다(슬랙·디스코드)`() {
        val (team, me) = organizerTeam()
        val stranger = db.sql("insert into app_user(email, display_name) values (?, '남') returning id").param("x${System.nanoTime()}@ex.test").query(Long::class.java).single()
        for (kind in listOf("slack", "discord")) {
            fun url() = if (kind == "slack") slack.installUrl(team, me) else slack.discordInstallUrl(team, me)
            fun finish(state: String, who: Long?) = if (kind == "slack") slack.finish("abc", state, who) else slack.discordFinish("abc", state, who)
            val other = stateOf(url())
            assertFailsWith<kr.teamlog.team.AccessDenied> { finish(other, stranger) } // 누른 사람이 다르면 거부
            assertFailsWith<kr.teamlog.team.AccessDenied> { finish(other, me) } // 그 state는 이미 소진
            val noLogin = stateOf(url())
            assertFailsWith<kr.teamlog.team.AccessDenied> { finish(noLogin, null) } // 로그인 안 한 채로도 거부
            val old = stateOf(url())
            db.sql("update oauth_state set expires_at = now() - interval '1 minute' where team_id = ?").param(team).update()
            assertFailsWith<kr.teamlog.team.AccessDenied> { finish(old, me) }
            assertEquals(0L, count("select count(*) from oauth_state where team_id = ?", team)) // 만료된 것도 꺼내져 남지 않는다
        }
        assertEquals(0L, count("select count(*) from slack_install where team_id = ?", team))
        assertEquals(0L, count("select count(*) from discord_install where team_id = ?", team))
    }

    @Test
    fun `시작한 뒤 정리 담당이 바뀌었거나 팀이 끝났거나 삭제가 예약되면 저장하지 않는다`() {
        val (team, me) = organizerTeam()
        val s1 = stateOf(slack.installUrl(team, me)); val d1 = stateOf(slack.discordInstallUrl(team, me))
        db.sql("update team_member set role = 'MEMBER' where team_id = ?").param(team).update() // 정리 담당 해임
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.finish("abc", s1, me) }
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.discordFinish("abc", d1, me) }
        db.sql("update team_member set role = 'ORGANIZER' where team_id = ?").param(team).update()
        val s2 = stateOf(slack.installUrl(team, me)); val d2 = stateOf(slack.discordInstallUrl(team, me))
        db.sql("update team set ends_on = ? where id = ?").params(java.time.LocalDate.now().minusDays(1), team).update() // 끝난 팀
        assertFailsWith<IllegalStateException> { slack.finish("abc", s2, me) }
        assertFailsWith<IllegalStateException> { slack.discordFinish("abc", d2, me) }
        db.sql("update team set ends_on = ? where id = ?").params(java.time.LocalDate.now().plusMonths(4), team).update()
        val s3 = stateOf(slack.installUrl(team, me))
        val d3 = stateOf(slack.discordInstallUrl(team, me))
        db.sql("update team set deletion_scheduled_at = now() + interval '7 days' where id = ?").param(team).update() // 삭제 예약
        assertFailsWith<IllegalStateException> { slack.finish("abc", s3, me) }
        assertFailsWith<IllegalStateException> { slack.discordFinish("abc", d3, me) }
        assertEquals(0L, count("select count(*) from slack_install where team_id = ?", team))
        assertEquals(0L, count("select count(*) from discord_install where team_id = ?", team))
    }

    @Test
    fun `다른 워크스페이스·서버로 바뀌면 옛 채널 연결이 지워지고 대화는 남는다, 같으면 그대로`() {
        val (team, me) = organizerTeam()
        ingest.uploadKakao(team, me, java.io.File("../fixtures/kakao/android_ko.txt").readText())
        val messages = count("select count(*) from message where team_id = ?", team)
        assert(messages > 0)
        try {
            workspaceId = "W1"; guildId = "G1"
            slack.finish("a", stateOf(slack.installUrl(team, me)), me); slack.discordFinish("a", stateOf(slack.discordInstallUrl(team, me)), me)
            db.sql("insert into slack_channel(team_id, channel_id) values (?, 'C1')").param(team).update()
            db.sql("insert into discord_channel(team_id, channel_id) values (?, '723456789012345678')").param(team).update()
            slack.finish("b", stateOf(slack.installUrl(team, me)), me); slack.discordFinish("b", stateOf(slack.discordInstallUrl(team, me)), me) // 같은 곳 다시: 그대로
            assertEquals(1L, count("select count(*) from slack_channel where team_id = ?", team))
            assertEquals(1L, count("select count(*) from discord_channel where team_id = ?", team))
            workspaceId = "W2"; guildId = "G2"
            slack.finish("c", stateOf(slack.installUrl(team, me)), me); slack.discordFinish("c", stateOf(slack.discordInstallUrl(team, me)), me)
            assertEquals(0L, count("select count(*) from slack_channel where team_id = ?", team))
            assertEquals(0L, count("select count(*) from discord_channel where team_id = ?", team))
            assertEquals("W2", db.sql("select workspace_id from slack_install where team_id = ?").param(team).query(String::class.java).single())
            assertEquals("G2", db.sql("select guild_id from discord_install where team_id = ?").param(team).query(String::class.java).single())
            assertEquals(messages, count("select count(*) from message where team_id = ?", team))
        } finally { workspaceId = "T1"; guildId = "G1" }
    }

    /** R130: 가져오기는 단톡방에 알린 지 6시간 뒤부터 */
    private fun noticed(team: Long) = db.sql("update team set noticed_at = now() - interval '7 hours' where id = ?").param(team).update()
}
