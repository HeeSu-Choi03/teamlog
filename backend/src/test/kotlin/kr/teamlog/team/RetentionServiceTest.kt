package kr.teamlog.team

import kr.teamlog.ingest.IngestService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.io.File
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@SpringBootTest
@Testcontainers
class RetentionServiceTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var svc: RetentionService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var ingest: IngestService
    @Autowired lateinit var db: JdbcClient
    @Autowired lateinit var ledger: kr.teamlog.ledger.LedgerService

    private var minjae = 0L
    private var team = 0L

    @BeforeEach
    fun setUp() {
        minjae = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("m-${System.nanoTime()}@ex.test").query(Long::class.java).single()
        team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        ingest.uploadKakao(team, minjae, File("../fixtures/kakao/android_ko.txt").readText())
        db.sql("insert into decision(team_id, topic, topic_norm, value, status) values (?, '발표일', '발표일', '18일', 'AI_CONFIDENT')").param(team).update()
    }

    @Test
    fun `지금 끝내기는 정리 담당만 할 수 있다`() {
        val h = db.sql("insert into app_user(email, display_name) values (?, '하린') returning id").param("h-${System.nanoTime()}@ex.test").query(Long::class.java).single()
        members.requestJoin(team, h, "하린"); members.approve(team, minjae, members.pending(team, minjae).single().id, "하린")
        assertFailsWith<AccessDenied> { svc.endNow(team, h) }
        assertEquals(1L, count("select count(*) from team where id = ? and ends_on > current_date"))
    }

    private fun count(sql: String) = db.sql(sql).param(team).query(Long::class.java).single()

    @Test
    fun `끝나는 날 다음 날부터 30일 뒤 원문만 지우고, 1년 뒤 팀째 지운다`() {
        val end = LocalDate.of(2026, 12, 18)
        db.sql("update team set ends_on = ? where id = ?").params(end, team).update()
        svc.purge(end.plusDays(30)) // 하루 전: 그대로
        assertEquals(0L, count("select count(*) from message where team_id = ? and body is null"))
        db.sql("insert into slack_install(team_id, workspace_id, token_enc) values (?, 'W1', 'enc')").param(team).update()
        db.sql("insert into slack_channel(team_id, channel_id, last_ts) values (?, 'C1', '0')").param(team).update()
        db.sql("insert into discord_install(team_id, guild_id) values (?, 'G1')").param(team).update()
        db.sql("insert into discord_channel(team_id, channel_id, last_id) values (?, '523456789012345678', 0)").param(team).update()
        db.sql("insert into sync_gate(team_id, kind, channel_id, last_at) values (?, 'slack', 'C1', now())").param(team).update()
        // R92: 끝나는 날이 안 지난 다른 팀의 토큰·채널은 남는다
        val live = members.createTeam("t2", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        db.sql("insert into slack_install(team_id, workspace_id, token_enc) values (?, 'W2', 'enc')").param(live).update()
        db.sql("insert into discord_channel(team_id, channel_id, last_id) values (?, '623456789012345678', 0)").param(live).update()
        svc.purge(end.plusDays(31))
        for (tbl in listOf("discord_install", "discord_channel", "sync_gate")) assertEquals(0L, count("select count(*) from $tbl where team_id = ?"), tbl)
        assertEquals(1L, db.sql("select count(*) from slack_install where team_id = ?").param(live).query(Long::class.java).single())
        assertEquals(1L, db.sql("select count(*) from discord_channel where team_id = ?").param(live).query(Long::class.java).single())
        assertEquals(0L, count("select count(*) from message where team_id = ? and body is not null"))
        assertEquals(0L, count("select count(*) from message where team_id = ? and (author_name <> '(지움)' or msg_key not like 'x%')")) // R83: 이름·파서 키도
        assertEquals(0L, count("select count(*) from slack_install where team_id = ?")) // R83: 봇 토큰도
        assertEquals(0L, count("select count(*) from slack_channel where team_id = ?"))
        assertEquals(1L, count("select count(*) from decision where team_id = ?")) // 결정 내용은 남는다
        svc.purge(end.plusYears(1).minusDays(1))
        assertEquals(1L, count("select count(*) from team where id = ?"))
        svc.purge(end.plusYears(1))
        assertEquals(0L, count("select count(*) from team where id = ?"))
    }

    @Test
    fun `당기기는 7일 여유, 늘리기는 한 번 최대 30일, 지운 뒤엔 못 바꾸고 정리·올리기도 막힌다`() {
        val today = RetentionService.today()
        db.sql("update team set ends_on = ? where id = ?").params(today.plusDays(10), team).update()
        assertFailsWith<IllegalArgumentException> { svc.setEndsOn(team, minjae, today.minusDays(1)) } // CR#98: 지난 날은 '팀 끝내기'로만
        assertFailsWith<IllegalArgumentException> { svc.setEndsOn(team, minjae, today.minusDays(30), endNow = true) } // 원문이 하루 뒤 지워질 날짜
        svc.setEndsOn(team, minjae, today.minusDays(24), endNow = true) // 원문 지우는 날 = 오늘+7
        assertFailsWith<IllegalArgumentException> { svc.setEndsOn(team, minjae, today.plusDays(7)) } // 30일 넘게 늘리기
        svc.setEndsOn(team, minjae, today)
        assertFailsWith<IllegalStateException> { svc.setEndsOn(team, minjae, today.plusDays(1)) } // 두 번째 늘리기
        db.sql("update team set ends_on = ? where id = ?").params(today.minusDays(31), team).update()
        assert(svc.rawExpired(team))
        assertFailsWith<IllegalStateException> { svc.setEndsOn(team, minjae, today) }
        assertFailsWith<IllegalStateException> { ingest.uploadKakao(team, minjae, "2026년 12월 1일 오후 1:00, 민재 : 새 글") }
        assertFailsWith<IllegalStateException> { ledger.summarize(team, minjae) }
        assertFailsWith<IllegalArgumentException> { members.createTeam("x", minjae, "민재", today.minusDays(1)) }
    }

    @Test
    fun `원문을 지울 때 신고 메모도 비우고, 지난 로그인 기록·만료 세션·1년 지난 요청 기록을 지운다`() {
        val end = LocalDate.of(2026, 12, 18)
        db.sql("update team set ends_on = ? where id = ?").params(end, team).update()
        val decision = db.sql("select id from decision where team_id = ?").param(team).query(Long::class.java).single()
        db.sql("insert into decision_report(team_id, decision_id, kind, note) values (?, ?, 'PRIVACY', '실명 홍길동')").params(team, decision).update()
        val mail = "p-${System.nanoTime()}@ex.test"
        db.sql("insert into login_code(email, code_hash, created_at, expires_at) values (?, 'h', now() - interval '2 days', now() - interval '47 hours'), (?, 'h', now(), now() + interval '10 minutes')").params(mail, mail).update()
        db.sql("insert into login_fail(email, ip, at) values (?, 'a', now() - interval '2 days'), (?, 'b', now())").params(mail, mail).update()
        db.sql("insert into login_session(token_hash, user_id, expires_at) values (?, ?, now() - interval '1 minute'), (?, ?, now() + interval '1 day')")
            .params("old-$mail", minjae, "new-$mail", minjae).update()
        db.sql("insert into data_request(kind, name, contact, due_on, done_at) values ('ACCESS', ?, 'c@ex.test', current_date, now() - interval '2 years'), ('ACCESS', ?, 'c@ex.test', current_date, now())").params("옛-$mail", "새-$mail").update()
        fun n(sql: String, p: String = mail) = db.sql(sql).param(p).query(Long::class.java).single()

        svc.purge(end.plusDays(30)) // 원문 지우는 날 하루 전: 신고 메모는 그대로, 시간이 지난 기록은 날짜와 상관없이 정리
        assertEquals("실명 홍길동", db.sql("select note from decision_report where team_id = ?").param(team).query(String::class.java).single())
        assertEquals(1L, n("select count(*) from login_code where email = ?"))
        assertEquals(1L, n("select count(*) from login_fail where email = ?"))
        assertEquals(0L, n("select count(*) from login_session where token_hash = ?", "old-$mail"))
        assertEquals(1L, n("select count(*) from login_session where token_hash = ?", "new-$mail"))
        assertEquals(0L, n("select count(*) from data_request where name = ?", "옛-$mail"))
        assertEquals(1L, n("select count(*) from data_request where name = ?", "새-$mail"))

        svc.purge(end.plusDays(31))
        assertEquals("", db.sql("select note from decision_report where team_id = ?").param(team).query(String::class.java).single())
        assertEquals(1L, count("select count(*) from decision where team_id = ?")) // 결정은 남는다
        assertEquals(1L, count("select count(*) from decision_report where team_id = ?")) // 신고 행 자체도 남는다
    }

    @Test
    fun `원문을 지울 때 끝나는 날이 아직 남은 다른 팀의 원문은 건드리지 않는다`() {
        val end = LocalDate.of(2026, 12, 18)
        db.sql("update team set ends_on = ? where id = ?").params(end, team).update()
        val extended = members.createTeam("늘림", minjae, "민재", LocalDate.now().plusMonths(4))
        ingest.uploadKakao(extended, minjae, File("../fixtures/kakao/android_ko.txt").readText())
        svc.purge(end.plusDays(31))
        assertEquals(0L, count("select count(*) from message where team_id = ? and body is not null"))
        assertEquals(0L, db.sql("select count(*) from message where team_id = ? and body is null").param(extended).query(Long::class.java).single())
    }

    @Test
    fun `지금 끝내기는 어제로, 이미 끝난 팀은 다시 못 끝낸다`() {
        svc.endNow(team, minjae)
        assertEquals(listOf(RetentionService.today().minusDays(1) to false), db.sql("select ends_on, ends_on_extended from team where id = ?").param(team).query { rs, _ -> rs.getObject(1, java.time.LocalDate::class.java) to rs.getBoolean(2) }.list()) // 서버와 같은 한국 날짜(DB current_date는 UTC)
        assertFailsWith<IllegalStateException> { svc.endNow(team, minjae) }
    }
}
