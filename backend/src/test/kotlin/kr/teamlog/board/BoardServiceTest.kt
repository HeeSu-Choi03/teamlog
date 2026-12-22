package kr.teamlog.board

import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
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
import kotlin.test.assertTrue

@SpringBootTest
@Testcontainers
class BoardServiceTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var board: BoardService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient

    private var minjae = 0L
    private var harin = 0L
    private var team = 0L
    private var mjTodo = 0L
    private var free = 0L

    private fun user(n: String) = db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$n${System.nanoTime()}@ex.test", n).query(Long::class.java).single()
    private fun memberId(u: Long) = members.requireApproved(team, u).id
    private fun todo(task: String, owner: Long?) = db.sql("insert into todo(team_id, task, owner_id) values (?, ?, ?) returning id").params(listOf<Any?>(team, task, owner)).query(Long::class.java).single()

    @BeforeEach
    fun setUp() {
        minjae = user("민재"); harin = user("하린")
        team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        members.requestJoin(team, harin, "하린")
        members.approve(team, minjae, members.pending(team, minjae).single().id, "하린")
        mjTodo = todo("발표 자료", memberId(minjae))
        todo("설문 정리", memberId(harin))
        free = todo("회의실 예약", null)
    }

    @Test
    fun `팀 전체와 내 할 일`() {
        assertEquals(3, board.board(team, harin).size)
        assertEquals(listOf("설문 정리"), board.board(team, harin, mineOnly = true).map { it.task })
    }

    @Test
    fun `할 일 직접 추가는 팀원은 자기 일만, 정리 담당은 누구에게나, 같은 이름은 한 번`() {
        board.add(team, harin, "발표 연습", null, memberId(harin))
        kotlin.test.assertFailsWith<IllegalArgumentException> { board.add(team, harin, "남의 일", null, memberId(minjae)) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { board.add(team, harin, "  ", null, memberId(harin)) }
        board.add(team, minjae, "장소 예약", kr.teamlog.team.RetentionService.today(), null)
        kotlin.test.assertFailsWith<IllegalStateException> { board.add(team, minjae, "장소 예약", null, null) }
        kotlin.test.assertFailsWith<IllegalStateException> { board.add(team, minjae, " 장소  예약", null, null) } // 공백만 달라도 같은 일
        kotlin.test.assertFailsWith<IllegalStateException> { board.add(team, minjae, "장소\u3000예약", null, null) } // 전각 공백도 같은 일
        kotlin.test.assertFailsWith<IllegalArgumentException> { board.add(team, minjae, "먼 일", java.time.LocalDate.of(9999, 1, 1), null) }
        assertEquals(listOf("설문 정리", "발표 연습"), board.board(team, harin, mineOnly = true).map { it.task })
        assertEquals(null, board.board(team, minjae).single { it.task == "장소 예약" }.ownerId)
    }

    @Test
    fun `마감은 정리 담당은 아무 일이나, 팀원은 자기 일만 바꾼다`() {
        val mine = board.board(team, harin, mineOnly = true).single().id
        val other = board.board(team, minjae).first { it.ownerId != memberId(harin) }.id
        val d3 = java.time.LocalDate.now().plusDays(3)
        board.setDue(team, harin, mine, d3)
        assertEquals(d3, board.board(team, harin).single { it.id == mine }.due)
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { board.setDue(team, harin, other, null) }
        board.setDue(team, minjae, other, d3)
        assertEquals(d3, board.board(team, minjae).single { it.id == other }.due)
        board.setDue(team, minjae, other, null)
        assertEquals(null, board.board(team, minjae).single { it.id == other }.due)
    }

    @Test
    fun `완료 체크는 담당자 본인만`() {
        assertFailsWith<AccessDenied> { board.setDone(team, harin, mjTodo, true) }
        board.setDone(team, minjae, mjTodo, true)
        assertTrue(board.board(team, minjae).single { it.id == mjTodo }.done)
    }

    @Test
    fun `담당자 없는 일은 먼저 맡은 사람만`() {
        board.claim(team, harin, free)
        assertFailsWith<IllegalStateException> { board.claim(team, minjae, free) }
        assertEquals("하린", board.board(team, minjae).single { it.id == free }.ownerName)
    }

    @Test
    fun `승인 안 된 사람은 보드를 못 본다`() {
        val x = user("낯선"); members.requestJoin(team, x, "낯선")
        assertFailsWith<AccessDenied> { board.board(team, x) }
    }

    @Test
    fun `정리 담당이 담당자를 정하고, 바뀌면 완료가 풀리고, 나간 팀원은 이름 대신 나간 팀원`() {
        val t = todo("발표 자료", null)
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { board.assign(team, harin, t, memberId(harin)) }
        board.assign(team, minjae, t, memberId(harin))
        board.setDone(team, harin, t, true)
        board.assign(team, minjae, t, memberId(harin)) // 같은 사람이면 완료 그대로
        kotlin.test.assertTrue(board.board(team, minjae).single { it.id == t }.done)
        board.assign(team, minjae, t, memberId(minjae))
        kotlin.test.assertFalse(board.board(team, minjae).single { it.id == t }.done)
        board.assign(team, minjae, t, memberId(harin))
        members.leave(team, harin)
        val done = todo("끝낸 일", null)
        db.sql("update todo set owner_id = (select id from team_member where team_id = ? and user_id = ?), done = true where id = ?").params(team, harin, done).update()
        board.board(team, minjae).single { it.id == done }.let { kotlin.test.assertTrue(it.ownerLeft && it.ownerName == null && it.ownerId == null) }
        board.assign(team, minjae, t, null)
        board.board(team, minjae).single { it.id == t }.let { kotlin.test.assertTrue(!it.ownerLeft && it.ownerName == null) } // 담당 없음은 나간 팀원이 아니다
        kotlin.test.assertFailsWith<IllegalArgumentException> { board.assign(team, minjae, t, 999_999) }
    }

    @Test
    fun `다른 팀의 할 일 번호로는 체크·마감·맡기·배정이 안 된다`() {
        val b = user("비")
        val teamB = members.createTeam("b", b, "비", java.time.LocalDate.now().plusMonths(4))
        val bId = members.requireApproved(teamB, b).id
        runCatching { board.setDone(teamB, b, mjTodo, true) }
        runCatching { board.setDue(teamB, b, mjTodo, java.time.LocalDate.now().plusDays(3)) }
        runCatching { board.claim(teamB, b, free) }
        runCatching { board.assign(teamB, b, free, bId) }
        runCatching { board.assign(teamB, b, mjTodo, null) }
        val rows = db.sql("select id, done, due, owner_id from todo where id in (?, ?)").params(mjTodo, free)
            .query { rs, _ -> rs.getLong(1) to Triple(rs.getBoolean(2), rs.getObject(3), rs.getObject(4) as Long?) }.list().toMap()
        assertEquals(Triple(false, null, memberId(minjae)), rows.getValue(mjTodo))
        assertEquals(Triple(false, null, null), rows.getValue(free))
    }
}
