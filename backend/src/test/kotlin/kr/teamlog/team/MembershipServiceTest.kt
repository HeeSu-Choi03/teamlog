package kr.teamlog.team

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@SpringBootTest
@Testcontainers
class MembershipServiceTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var svc: MembershipService
    @Autowired lateinit var db: JdbcClient

    private fun user(name: String) =
        db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$name-${System.nanoTime()}@ex.test", name).query(Long::class.java).single()

    private var minjae = 0L
    private var harin = 0L
    private var team = 0L

    @BeforeEach
    fun setUp() {
        minjae = user("민재"); harin = user("하린")
        team = svc.createTeam("도시재생 캡스톤 3조", minjae, "민재")
    }

    @Test
    fun `승인 전에는 장부를 볼 수 없고 승인 뒤엔 볼 수 있다`() {
        svc.requestJoin(team, harin, "하린")
        assertFailsWith<AccessDenied> { svc.requireApproved(team, harin) }
        val req = svc.pending(team, minjae).single()
        svc.approve(team, minjae, req.id, "하린")
        assertEquals("하린", svc.requireApproved(team, harin).chatName)
    }

    @Test
    fun `멤버는 승인할 수 없고 승인 대기 목록도 못 본다`() {
        val dy = user("도윤")
        svc.requestJoin(team, harin, "하린")
        svc.approve(team, minjae, svc.pending(team, minjae).single().id, "하린")
        svc.requestJoin(team, dy, "도윤")
        assertFailsWith<AccessDenied> { svc.pending(team, harin) }
        assertFailsWith<AccessDenied> { svc.approve(team, harin, 1, "도윤") }
    }

    @Test
    fun `대화 속 이름 하나에는 승인된 사람 한 명만`() {
        val fake = user("가짜하린")
        svc.requestJoin(team, harin, "하린")
        svc.requestJoin(team, fake, "하린")
        val (a, b) = svc.pending(team, minjae)
        svc.approve(team, minjae, a.id, "하린")
        assertFailsWith<DuplicateKeyException> { svc.approve(team, minjae, b.id, "하린") }
    }

    @Test
    fun `거절된 사람은 다시 요청할 수 없다`() {
        svc.requestJoin(team, harin, "하린")
        svc.reject(team, minjae, svc.pending(team, minjae).single().id)
        assertFailsWith<AccessDenied> { svc.requestJoin(team, harin, "하린") }
    }

    @Test
    fun `나갔다 다시 오면 역할과 대화 속 이름을 초기화하고 다시 승인받는다`() {
        val dy = user("도윤")
        svc.requestJoin(team, dy, "도윤")
        svc.approve(team, minjae, svc.pending(team, minjae).single().id, "도윤")
        db.sql("update team_member set role = 'ORGANIZER', status = 'LEFT' where user_id = ?").param(dy).update()
        svc.requestJoin(team, dy, "도윤2")
        val again = svc.pending(team, minjae).single()
        assertEquals("MEMBER", again.role)
        assertEquals(null, again.chatName)
        assertFailsWith<AccessDenied> { svc.requireApproved(team, dy) }
    }
}
