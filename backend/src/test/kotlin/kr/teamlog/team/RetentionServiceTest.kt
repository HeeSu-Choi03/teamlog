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

    private fun count(sql: String) = db.sql(sql).param(team).query(Long::class.java).single()

    @Test
    fun `끝나는 날 다음 날부터 30일 뒤 원문만 지우고, 1년 뒤 팀째 지운다`() {
        val end = LocalDate.of(2026, 12, 18)
        db.sql("update team set ends_on = ? where id = ?").params(end, team).update()
        svc.purge(end.plusDays(30)) // 하루 전: 그대로
        assertEquals(0L, count("select count(*) from message where team_id = ? and body is null"))
        svc.purge(end.plusDays(31))
        assertEquals(0L, count("select count(*) from message where team_id = ? and body is not null"))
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
        assertFailsWith<IllegalArgumentException> { svc.setEndsOn(team, minjae, today.minusDays(30)) } // 원문이 하루 뒤 지워질 날짜
        svc.setEndsOn(team, minjae, today.minusDays(24)) // 원문 지우는 날 = 오늘+7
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
}
