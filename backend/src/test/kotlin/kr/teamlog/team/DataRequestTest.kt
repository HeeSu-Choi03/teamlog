package kr.teamlog.team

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

@SpringBootTest
@Testcontainers
class DataRequestTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var svc: DataRequestService
    @Autowired lateinit var db: JdbcClient

    @Test
    fun `열람 요청은 숨은 글자와 잘못된 종류를 거부하고, 전체 하루 300건이 차면 받지 않는다`() {
        fun send(kind: String = "ACCESS", name: String = "하린", chat: String = "하린", detail: String = "내 글 보여 주세요", contact: String = "h${System.nanoTime()}@ex.test") =
            svc.submit(kind, name, contact, "캡스톤", chat, detail)
        assertFailsWith<IllegalArgumentException> { send(kind = "EDIT") }
        listOf("a\u202Eb", "a\u0000b", "a\u200Bb").forEach { v -> // 방향 바꾸기·NUL·보이지 않는 글자
            val e = assertFailsWith<IllegalArgumentException> { send(name = v) }
            assertEquals("쓸 수 없는 글자가 들어 있어요", e.message)
        }
        assertFailsWith<IllegalArgumentException> { send(chat = "하\n린") }
        assertFailsWith<IllegalArgumentException> { send(detail = "본문\u202E") }
        send(detail = "줄바꿈\t탭\n은 괜찮다") // 줄바꿈·탭은 허용
        db.sql("delete from data_request").update()
        repeat(10) { svc.submit("ACCESS", "하린", "ip$it-${System.nanoTime()}@ex.test", "", "하린", "x", ip = "10.7.7.7") }
        assertFailsWith<IllegalStateException> { svc.submit("ACCESS", "하린", "ip-x${System.nanoTime()}@ex.test", "", "하린", "x", ip = "10.7.7.7") } // R113: 한 IP 하루 10건
        svc.submit("ACCESS", "하린", "ip-y${System.nanoTime()}@ex.test", "", "하린", "x", ip = "10.7.7.8")
        db.sql("delete from data_request").update()
        db.sql("insert into data_request(kind, name, contact, team_hint, chat_name, detail, due_on) select 'ACCESS', 'n', 'c' || g || '@ex.test', '', '', '', current_date from generate_series(1, 300) g").update()
        val e = assertFailsWith<IllegalStateException> { send() }
        assertEquals("지금은 요청을 받을 수 없어요. 내일 다시 보내 주세요", e.message)
        assertEquals(300L, db.sql("select count(*) from data_request").query(Long::class.java).single())
        db.sql("delete from data_request").update()
    }
}
