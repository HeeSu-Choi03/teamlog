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

@SpringBootTest(properties = ["DISCORD_BOT_TOKEN=bot", "SLACK_CLIENT_ID=cid", "SLACK_CLIENT_SECRET=sec", "TEAMLOG_TOKEN_KEY=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="])
@Testcontainers
class SlackInstallTest {
    companion object {
        @Container @ServiceConnection @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @TestConfiguration
    class Fakes { @Bean fun oauth() = SlackOAuth { code, _ -> SlackGrant("xoxb-$code", "T1", "우리 워크스페이스") } }

    @Autowired lateinit var slack: SlackInstallService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient

    @Test
    fun `설치하면 토큰을 암호화해 저장하고, state는 한 번만, 가져오기는 그 토큰으로`() {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("s${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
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
        db.sql("insert into slack_channel(team_id, channel_id) values (?, 'C1')").param(team).update()
        slack.syncSlack(team, me, "C1")
        assertEquals("xoxb-abc", used)
        assertFailsWith<IllegalStateException> { slack.syncSlack(team, me, "C1") } // 1분에 한 번
        slack.uninstall(team, me)
        assertFailsWith<IllegalStateException> { slack.syncSlack(team, me, "C1") }
    }

    @Test
    fun `디스코드는 이 팀이 초대한 서버의 채널만 가져온다`() {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("g${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        db.sql("insert into discord_install(team_id, guild_id) values (?, 'G1')").param(team).update()
        db.sql("insert into discord_channel(team_id, channel_id) values (?, '523456789012345678'), (?, '623456789012345678')").params(team, team).update()
        slack.discordApi = { _ -> object : DiscordApi {
            override fun messages(channel: String, after: Long) = emptyList<Map<String, Any?>>()
            override fun canReadContent() = true
            override fun guildOf(channel: String) = if (channel == "523456789012345678") "G1" else "OTHER"
        } }
        slack.syncDiscord(team, me, "523456789012345678")
        assertFailsWith<kr.teamlog.team.AccessDenied> { slack.syncDiscord(team, me, "623456789012345678") }
    }
}
