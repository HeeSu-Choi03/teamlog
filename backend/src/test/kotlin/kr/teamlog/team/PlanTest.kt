package kr.teamlog.team

import kr.teamlog.ingest.IngestService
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
import kotlin.test.assertFailsWith

@SpringBootTest(properties = ["teamlog.billing=true"])
@Testcontainers
class PlanTest {
    companion object {
        @Container @ServiceConnection @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var ingest: IngestService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient

    @Test
    fun `결제가 켜지면 무료 팀은 세 번까지, 유료 팀은 계속`() {
        val me = db.sql("insert into app_user(email, display_name) values (?, '민재') returning id").param("p${System.nanoTime()}@ex.test").query(Long::class.java).single()
        val team = members.createTeam("t", me, "민재", java.time.LocalDate.now().plusMonths(4))
        val text = File("../fixtures/kakao/android_ko.txt").readText()
        repeat(3) { ingest.uploadKakao(team, me, text) }
        assertFailsWith<IllegalStateException> { ingest.uploadKakao(team, me, text) }
        db.sql("update team set plan = 'PAID', paid_at = now() where id = ?").param(team).update()
        ingest.uploadKakao(team, me, text)
    }
}
