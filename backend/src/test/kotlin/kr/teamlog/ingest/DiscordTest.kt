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

/** 가짜 디스코드: after 다음 메시지를 한 쪽 pageSize개씩, 최신순으로(실제 API처럼) */
class FakeDiscord(var messages: List<Map<String, Any?>>, private val pageSize: Int = 100, var content: Boolean = true) : DiscordApi {
    val afters = mutableListOf<Long>()
    override fun canReadContent() = content
    override fun messages(channel: String, after: Long): List<Map<String, Any?>> {
        afters += after
        return messages.filter { (it["id"] as String).toLong() > after }.sortedBy { (it["id"] as String).toLong() }
            .take(pageSize).reversed()
    }
}

private val minjae = mapOf("id" to "1", "username" to "minjae", "global_name" to "민재")
private val harin = mapOf("id" to "2", "username" to "harin", "global_name" to "하린")
private val bot = mapOf("id" to "9", "username" to "bot", "bot" to true)

fun dmsg(id: Long, author: Map<String, Any?>, content: String, type: Int = 0, mentions: List<Map<String, Any?>> = emptyList()) =
    mapOf("id" to id.toString(), "type" to type, "author" to author, "content" to content, "mentions" to mentions,
        "timestamp" to java.time.Instant.ofEpochSecond(1765357200L + (id - 100) * 30).toString())

class DiscordFetchTest {
    @Test
    fun `쪽을 넘겨 모두 가져오고, 사람 글만 오래된 순으로, 멘션을 이름으로 푼다`() {
        val api = FakeDiscord(listOf(
            dmsg(100, minjae, "발표는 <@2> 확인 후 18일로", mentions = listOf(harin)),
            dmsg(101, harin, "좋아 <#55> 에 올릴게 <:ok:77>"),
            dmsg(102, bot, "봇 알림"),
            dmsg(103, harin, "고정함", type = 6),
            dmsg(104, harin, "답장이야", type = 19),
        ), pageSize = 2)
        val (ms, newest) = DiscordFetch.history(api, "C1", null)
        assertEquals(listOf("민재", "하린", "하린"), ms.map { it.author })
        assertEquals(listOf("발표는 @하린 확인 후 18일로", "좋아 #채널 에 올릴게 :ok:", "답장이야"), ms.map { it.body })
        assertEquals("2025-12-10T18:00", ms.first().at) // 1765357200 = 2025-12-10 18:00 KST
        assertEquals(104L, newest)
        assertEquals(listOf(0L, 101L, 103L, 104L), api.afters)
    }
}

class DiscordBlankTest {
    @Test
    fun `투표·전달처럼 본문이 빈 글은 건너뛰고 위치는 넘어간다`() {
        val poll = dmsg(101, harin, "") + ("poll" to mapOf("question" to mapOf("text" to "언제?")))
        val api = FakeDiscord(listOf(dmsg(100, minjae, "ok"), poll, dmsg(102, harin, ""), dmsg(103, minjae, "다음")))
        val f = DiscordFetch.history(api, "C1", null)
        assertEquals(listOf("ok", "다음"), f.messages.map { it.body })
        assertEquals(103L, f.newest)
    }
}

@SpringBootTest
@Testcontainers
class DiscordSyncTest {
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
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("m${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        db.sql("insert into opt_out(team_id, chat_name) values (?, '하린')").param(team).update()
        val api = FakeDiscord(listOf(dmsg(100, minjae, "a"), dmsg(101, harin, "b")))
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { svc.syncDiscord(team, me, "123456789012345678", api) }
        svc.connectChannel(team, me, "DISCORD", "123456789012345678")
        api.content = false // 내용 권한이 꺼져 있으면 가져오지 않고 알린다
        kotlin.test.assertFailsWith<IllegalStateException> { svc.syncDiscord(team, me, "123456789012345678", api) }
        api.content = true

        assertEquals(2, svc.syncDiscord(team, me, "123456789012345678", api)!!.added)
        assertNull(svc.syncDiscord(team, me, "123456789012345678", api))
        assertEquals(101L, api.afters.last())
        api.messages = api.messages + dmsg(102, minjae, "c")
        assertEquals(1, svc.syncDiscord(team, me, "123456789012345678", api)!!.added)
        val rows = db.sql("select author_name, body from message where team_id = ? order by at, seq").param(team).query { rs, _ -> rs.getString(1) to rs.getString(2) }.list()
        assertEquals(listOf("민재" to "a", "하린" to null, "민재" to "c"), rows)
    }

    @Test
    fun `연결 해제하면 가져오기가 막히고, 다시 연결해 가져와도 중복은 안 들어간다`() {
        val ch = "223456789012345678"
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("u${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        val api = FakeDiscord(listOf(dmsg(100, minjae, "a"), dmsg(101, harin, "b")))
        svc.connectChannel(team, me, "DISCORD", ch)
        assertEquals(2, svc.syncDiscord(team, me, ch, api)!!.added)
        assertEquals(listOf("DISCORD" to ch), svc.channels(team, me))
        svc.disconnectChannel(team, me, "DISCORD", ch)
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { svc.syncDiscord(team, me, ch, api) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { svc.disconnectChannel(team, me, "DISCORD", ch) }
        svc.connectChannel(team, me, "DISCORD", ch)
        val again = svc.syncDiscord(team, me, ch, api)!!
        assertEquals(0, again.added)
        assertEquals(2, again.duplicate)
    }

    @Test
    fun `가져오는 사이 해제 뒤 다시 연결되면 옛 가져오기는 버리고, 삭제 예약 팀은 받기 전에 막는다`() {
        val ch = "323456789012345678"
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("v${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        svc.connectChannel(team, me, "DISCORD", ch)
        val inner = FakeDiscord(listOf(dmsg(100, minjae, "a")))
        val racing = object : DiscordApi by inner {
            override fun messages(channel: String, after: Long): List<Map<String, Any?>> {
                if (after == 0L) { svc.disconnectChannel(team, me, "DISCORD", ch); svc.connectChannel(team, me, "DISCORD", ch) }
                return inner.messages(channel, after)
            }
        }
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { svc.syncDiscord(team, me, ch, racing) }
        assertNull(db.sql("select last_id from discord_channel where team_id = ?").param(team).query { rs, _ -> rs.getObject(1) as Long? }.list().first())
        members.scheduleDeletion(team, me)
        inner.afters.clear()
        kotlin.test.assertFailsWith<IllegalStateException> { svc.syncDiscord(team, me, ch, inner) }
        assertEquals(0, inner.afters.size) // 받기 전에 막힘
    }

    @Test
    fun `디스코드 ID로 연결하면 이름을 바꾼 뒤의 글도 빼기가 적용된다`() {
        val ch = "423456789012345678"
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("a${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        svc.connectChannel(team, me, "DISCORD", ch)
        val renamed = mapOf("id" to "1", "username" to "mj_new", "global_name" to "새이름")
        svc.syncDiscord(team, me, ch, FakeDiscord(listOf(dmsg(100, renamed, "발표는 18일"), dmsg(101, harin, "좋아요"))))
        assertEquals(listOf("discord:1", "discord:2"), svc.unlinkedAccounts(team, me).map { it.first })
        kotlin.test.assertFailsWith<IllegalArgumentException> { svc.linkAccount(team, me, "discord:999") }
        // 팀원(정리 담당 아님)은 대화 속 이름이 다른 ID를 자기 것으로 연결할 수 없다
        val hr = db.sql("insert into app_user(email, display_name) values (?, '하린') returning id").param("h${System.nanoTime()}@ex.test").query(Long::class.java).single()
        members.requestJoin(team, hr, "하린")
        val hrMember = members.pending(team, me).single().id
        members.approve(team, me, hrMember, "하린")
        kotlin.test.assertFailsWith<IllegalStateException> { svc.linkAccount(team, hr, "discord:1") }
        svc.linkAccount(team, hr, "discord:2") // 이름이 같으면 직접
        kotlin.test.assertEquals(listOf("discord:2"), svc.linkedAccounts(team, me).map { it["account"] }) // R177: 연결 목록
        svc.unlinkAccount(team, me, "discord:2")
        svc.linkAccount(team, me, "discord:1")
        svc.optOut(team, me)
        val bodies = { db.sql("select author_name, body from message where team_id = ? order by msg_key").param(team).query { rs, _ -> rs.getString(1) to rs.getString(2) }.list() }
        assertEquals(listOf("새이름" to null, "하린" to "좋아요"), bodies())
        svc.syncDiscord(team, me, ch, FakeDiscord(listOf(dmsg(102, mapOf("id" to "1", "username" to "x", "global_name" to "또다른이름"), "17일로"))))
        assertNull(db.sql("select body from message where team_id = ? and author_name = '또다른이름'").param(team).query { rs, _ -> rs.getString(1) }.list().first())
        // R93: 정리 담당이 연결을 풀어도 그 ID의 빼기는 남는다
        svc.unlinkAccount(team, me, "discord:1")
        svc.syncDiscord(team, me, ch, FakeDiscord(listOf(dmsg(103, mapOf("id" to "1", "username" to "x", "global_name" to "세번째이름"), "16일로"))))
        assertNull(db.sql("select body from message where team_id = ? and author_name = '세번째이름'").param(team).query { rs, _ -> rs.getString(1) }.list().firstOrNull())
    }
    @Test
    fun `빼기한 팀원 이름에 계정을 연결하면 그 계정의 기존 글도 빠지고, 이미 연결된 계정은 다른 팀원이 못 가져간다`() {
        val ch = "523456789012345678"
        fun user(n: String) = db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$n${System.nanoTime()}@ex.test", n).query(Long::class.java).single()
        val me = user("민재"); val hr = user("하린")
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        members.requestJoin(team, hr, "하린")
        members.approve(team, me, members.pending(team, me).single().id, "하린")
        val hrMember = members.requireApproved(team, hr).id
        svc.connectChannel(team, me, "DISCORD", ch)
        val nick = mapOf("id" to "5", "username" to "n5", "global_name" to "별명")
        val mj = mapOf("id" to "6", "username" to "m6", "global_name" to "민재")
        svc.syncDiscord(team, me, ch, FakeDiscord(listOf(dmsg(100, nick, "a"), dmsg(101, nick, "b"), dmsg(102, nick, "c"), dmsg(103, mj, "d"))))
        db.sql("insert into opt_out(team_id, chat_name) values (?, '하린')").param(team).update() // 하린이 빼기 (계정 연결 전)
        val live = { db.sql("select count(*) from message where team_id = ? and author_name = '별명' and body is not null and not excluded").param(team).query(Long::class.java).single() }
        assertEquals(3L, live())
        svc.linkAccount(team, me, "discord:5", hrMember) // 정리 담당이 이름이 다른 계정을 하린에게 연결
        assertEquals(0L, live())
        assertEquals(3L, db.sql("select count(*) from message where team_id = ? and author_name = '별명' and body is null and excluded and author_aliases is null").param(team).query(Long::class.java).single())
        // 이미 민재에게 연결된 계정은 다른 팀원 몫으로 가져갈 수 없다
        svc.linkAccount(team, me, "discord:6")
        val e = kotlin.test.assertFailsWith<IllegalStateException> { svc.linkAccount(team, me, "discord:6", hrMember) }
        assertEquals("다른 팀원이 이미 연결한 계정이에요", e.message)
    }

    @Test
    fun `메시지 기록은 하루 20개까지`() {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("n${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        repeat(20) { svc.note(team, me, "민재", "메모 $it") }
        val e = kotlin.test.assertFailsWith<IllegalStateException> { svc.note(team, me, "민재", "메모 21") }
        assertEquals("메시지 기록은 하루 20개까지예요. 많으면 대화를 올려 주세요", e.message)
    }
}
