package kr.teamlog.team

import kr.teamlog.board.BoardService
import kr.teamlog.ingest.IngestService
import kr.teamlog.ingest.SlackInstallService
import kr.teamlog.notice.NoticeService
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
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** R117: 권한·끝난 팀·보관 기간처럼 깨지면 데이터가 새거나 남는 경계 */
@SpringBootTest
@Testcontainers
class GuardTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var board: BoardService
    @Autowired lateinit var ingest: IngestService
    @Autowired lateinit var slack: SlackInstallService
    @Autowired lateinit var notices: NoticeService
    @Autowired lateinit var db: JdbcClient

    private var minjae = 0L
    private var harin = 0L
    private var team = 0L

    private fun user(n: String) = db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$n${System.nanoTime()}@ex.test", n).query(Long::class.java).single()
    private fun end() = db.sql("update team set ends_on = ? where id = ?").params(RetentionService.today().minusDays(1), team).update()

    @BeforeEach
    fun setUp() {
        minjae = user("민재"); harin = user("하린")
        team = members.createTeam("t", minjae, "민재", RetentionService.today().plusMonths(4))
        members.requestJoin(team, harin, "하린")
        members.approve(team, minjae, members.pending(team, minjae).single().id, "하린")
    }

    @Test
    fun `팀원은 남의 계정을 자기 것으로 잇지 못한다`() {
        val other = members.requireApproved(team, minjae).id
        assertFailsWith<AccessDenied> { ingest.linkAccount(team, harin, "slack:U1", memberId = other) }
    }

    @Test
    fun `팀원은 슬랙·디스코드를 설치하거나 끊지 못한다`() {
        assertFailsWith<AccessDenied> { slack.installUrl(team, harin) }
        assertFailsWith<AccessDenied> { slack.discordInstallUrl(team, harin) }
        assertFailsWith<AccessDenied> { slack.uninstall(team, harin) }
    }

    @Test
    fun `끝난 팀은 할 일을 바꾸거나 새 팀원을 받지 못한다`() {
        val todo = db.sql("insert into todo(team_id, task) values (?, '회의실 예약') returning id").param(team).query(Long::class.java).single()
        val sj = user("서진")
        members.requestJoin(team, sj, "서진")
        val req = members.pending(team, minjae).single().id
        end()
        assertFailsWith<IllegalStateException> { board.add(team, minjae, "새 일", null, null) }
        assertFailsWith<IllegalStateException> { board.setDone(team, harin, todo, true) }
        assertFailsWith<IllegalStateException> { board.claim(team, harin, todo) }
        assertFailsWith<IllegalStateException> { members.approve(team, minjae, req, "서진") }
        assertEquals(1, board.board(team, harin).size) // 읽기는 된다
    }

    @Test
    fun `알림은 30일이 지나면 지운다`() {
        val me = members.requireApproved(team, minjae).id
        fun add(days: Int) = db.sql("insert into notice(team_id, kind, member_id, created_at) values (?, 'JOINED', ?, now() - make_interval(days => ?))").params(team, me, days).update()
        add(31); add(29)
        notices.purge()
        assertEquals(1L, db.sql("select count(*) from notice where team_id = ? and kind = 'JOINED' and member_id = ? and created_at < now() - interval '20 days'").params(team, me).query(Long::class.java).single())
    }

    @Test
    fun `정리 담당 둘이 동시에 나가도 한 명은 남는다`() {
        members.setRole(team, minjae, members.requireApproved(team, harin).id, true)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val start = java.util.concurrent.CountDownLatch(1)
        val results = listOf(minjae, harin).map { u -> pool.submit<Result<Unit>> { start.await(); runCatching { members.leave(team, u) } } }
        start.countDown()
        val ok = results.map { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, ok.count { it.isSuccess }) // 잠금 덕분에 둘 다 나가지 못한다
        assertEquals(1L, db.sql("select count(*) from team_member where team_id = ? and status = 'APPROVED' and role = 'ORGANIZER'").param(team).query(Long::class.java).single())
    }
}
