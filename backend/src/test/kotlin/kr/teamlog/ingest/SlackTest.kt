package kr.teamlog.ingest

import kr.teamlog.team.MembershipService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 가짜 슬랙: 채널 기록(최신순, 2쪽으로 나뉨)과 사용자 정보 */
class FakeSlack(var messages: List<Map<String, Any?>>) : SlackApi {
    val calls = mutableListOf<Pair<String, Map<String, String>>>()
    override fun call(method: String, params: Map<String, String>): Map<String, Any?> {
        calls += method to params
        return when (method) {
            "users.info" -> mapOf("ok" to true, "user" to mapOf("name" to "x", "profile" to mapOf("display_name" to mapOf("U1" to "민재", "U2" to "하린")[params["user"]].orEmpty(), "real_name" to "실명")))
            "conversations.history" -> {
                val oldest = params["oldest"]?.toBigDecimal()
                val all = messages.filter { oldest == null || (it["ts"] as String).toBigDecimal() > oldest }.sortedByDescending { (it["ts"] as String).toBigDecimal() }
                val page = if (params["cursor"] == null) all.take(2) else all.drop(2)
                mapOf("ok" to true, "messages" to page, "response_metadata" to mapOf("next_cursor" to if (params["cursor"] == null && all.size > 2) "p2" else ""))
            }
            else -> error(method)
        }
    }
}

fun msg(ts: String, user: String, text: String, subtype: String? = null) = mapOf("ts" to ts, "user" to user, "text" to text, "subtype" to subtype)

class SlackFetchTest {
    @Test
    fun `쪽을 넘겨 모두 가져오고, 사람 글만 오래된 순으로, 이름·링크를 풀어 쓴다`() {
        // 1765357200 = 2025-12-10 18:00 KST
        val api = FakeSlack(listOf(
            msg("1765357200.000100", "U1", "발표는 <@U2> 확인 후 18일로"),
            msg("1765357201.000200", "U2", "좋아 &amp; <https://ex.test/a|자료> 볼게"),
            msg("1765357202.000300", "U2", "", null),
            msg("1765357203.000400", "U2", "님이 들어왔습니다", "channel_join"),
            msg("1765357260.000500", "U1", "스레드에서 채널로", "thread_broadcast"),
        ))
        val (ms, newest) = SlackFetch.history(api, "C1", null)
        assertEquals(listOf("민재", "하린", "민재"), ms.map { it.author })
        assertEquals(listOf("발표는 @하린 확인 후 18일로", "좋아 & 자료 볼게", "스레드에서 채널로"), ms.map { it.body })
        assertEquals(listOf("2025-12-10T18:00", "2025-12-10T18:00", "2025-12-10T18:01"), ms.map { it.at })
        assertEquals(listOf(0, 1000, 0), ms.map { it.seq }) // 그 분 안의 밀리초
        assertEquals("1765357260.000500", newest)
        assertEquals(SlackFetch.key("C1", "1765357200.000100"), ms.first().key)
        assertEquals(2, api.calls.count { it.first == "conversations.history" })
        assertEquals(2, api.calls.count { it.first == "users.info" }) // 사람마다 한 번
    }
}

@SpringBootTest
@Testcontainers
class SlackSyncTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var svc: IngestService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient

    @Test
    fun `지난번 이후만 가져오고, 빼기한 사람 본문은 저장하지 않는다`() {
        val minjae = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("m${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        db.sql("insert into opt_out(team_id, chat_name) values (?, '하린')").param(team).update()
        val api = FakeSlack(listOf(msg("1765357200.000100", "U1", "a"), msg("1765357201.000200", "U2", "b"), msg("1765357202.000300", "U1", "c")))
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { svc.syncSlack(team, minjae, "C0000001A", api) }
        svc.connectChannel(team, minjae, "SLACK", "C0000001A")

        val r1 = svc.syncSlack(team, minjae, "C0000001A", api)!!
        assertEquals(3, r1.added)
        assertEquals(1, r1.excluded)
        assertNull(svc.syncSlack(team, minjae, "C0000001A", api))
        assertEquals("1765357202.000300", api.calls.last { it.first == "conversations.history" }.second["oldest"])

        api.messages = api.messages + msg("1765357300.000100", "U1", "d")
        assertEquals(1, svc.syncSlack(team, minjae, "C0000001A", api)!!.added)
        val rows = db.sql("select author_name, body from message where team_id = ? order by at, seq").param(team).query { rs, _ -> rs.getString(1) to rs.getString(2) }.list()
        assertEquals(listOf("민재" to "a", "하린" to null, "민재" to "c", "민재" to "d"), rows)
    }

    @Test
    fun `슬랙 이름이 카톡 이름과 달라도 다른 이름 중 하나가 맞으면 빼고, 나중에 빼기해도 지운다`() {
        val minjae = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("m${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        svc.connectChannel(team, minjae, "SLACK", "C0000002B")
        // 표시 이름은 "harin.k", 실명이 "하린"
        val api = object : SlackApi {
            val inner = FakeSlack(listOf(msg("1765357200.000100", "U2", "비밀"), msg("1765357201.000100", "U1", "공개")))
            override fun call(method: String, params: Map<String, String>) =
                if (method == "users.info") mapOf("ok" to true, "user" to mapOf("name" to "u", "profile" to mapOf("display_name" to (if (params["user"] == "U2") "harin.k" else "mj"), "real_name" to (if (params["user"] == "U2") "하린" else "민재"))))
                else inner.call(method, params)
        }
        db.sql("insert into opt_out(team_id, chat_name) values (?, '하 린')").param(team).update()
        assertEquals(1, svc.syncSlack(team, minjae, "C0000002B", api)!!.excluded)

        // 빼기 전에 들어온 글도 나중 빼기로 지워진다(민재가 실명으로 빼기)
        db.sql("update team_member set chat_name = '민재' where team_id = ? and status = 'APPROVED'").param(team).update()
        svc.optOut(team, minjae)
        assertEquals(0L, db.sql("select count(*) from message where team_id = ? and body is not null").param(team).query(Long::class.java).single())
    }

    @Test
    fun `지워진 사용자 글은 건너뛰고 계속, 연결 오류면 멈추고 위치는 그대로`() {
        val minjae = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("m${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        svc.connectChannel(team, minjae, "SLACK", "C0000003C")
        val inner = FakeSlack(listOf(msg("1765357200.000100", "UGONE", "비밀"), msg("1765357201.000100", "U1", "<@UGONE> 확인"),
            mapOf("ts" to "1765357202.000100", "user" to "UBOT", "bot_id" to "B1", "subtype" to null, "text" to "배포 완료")))
        var down = true
        val api = SlackApi { m, p ->
            when {
                m == "users.info" && down -> throw SlackError("ratelimited")
                m == "users.info" && p["user"] == "UGONE" -> throw SlackError("user_not_found")
                else -> inner.call(m, p)
            }
        }
        kotlin.test.assertFailsWith<SlackError> { svc.syncSlack(team, minjae, "C0000003C", api) }
        assertNull(db.sql("select last_ts from slack_channel where team_id = ?").param(team).query { rs, _ -> rs.getString(1) }.list().first())
        down = false
        assertEquals(1, svc.syncSlack(team, minjae, "C0000003C", api)!!.added)
        assertEquals(listOf("@알 수 없음 확인"), db.sql("select body from message where team_id = ?").param(team).query { rs, _ -> rs.getString(1) }.list())
    }

    @Test
    fun `채널 ID 형식이 아니면 연결하지 않는다`() {
        val minjae = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("m${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        for ((k, c) in listOf("SLACK" to "c9", "DISCORD" to "0123", "DISCORD" to "abc"))
            kotlin.test.assertFailsWith<IllegalArgumentException>(c) { svc.connectChannel(team, minjae, k, c) }
    }
}
