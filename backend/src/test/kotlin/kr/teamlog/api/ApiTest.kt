package kr.teamlog.api

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.io.File

@SpringBootTest(properties = ["teamlog.dev-auth=true", "DKU_API_KEY="]) // 실제 AI 호출 없이: 키 없음 → 503 확인
@org.springframework.test.context.ActiveProfiles("local")
@AutoConfigureMockMvc
@Testcontainers
class ApiTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var db: JdbcClient
    @Autowired lateinit var retention: kr.teamlog.team.RetentionService

    private fun user(n: String) = db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$n${System.nanoTime()}@ex.test", n).query(Long::class.java).single()

    @Test
    fun `팀 만들기부터 승인·올리기·보드까지, 오류는 상태 코드로`() {
        val mj = user("민재"); val hr = user("하린")
        val end = java.time.LocalDate.now().plusMonths(3)
        mvc.perform(post("/api/teams").contentType(MediaType.APPLICATION_JSON).content("""{"name":"t","creatorName":"민재","endsOn":"$end"}"""))
            .andExpect(status().isUnauthorized)
        val res = mvc.perform(post("/api/teams").header("X-Dev-User", mj).contentType(MediaType.APPLICATION_JSON).content("""{"name":"t","creatorName":"민재","endsOn":"$end"}"""))
            .andExpect(status().isOk).andReturn().response.contentAsString
        val t = Regex("\\d+").find(res)!!.value
        mvc.perform(get("/api/teams/$t/board").header("X-Dev-User", hr)).andExpect(status().isForbidden)
        mvc.perform(post("/api/teams/$t/join").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content("""{"writtenName":"하린"}""")).andExpect(status().isNotFound) // 팀 번호로는 못 들어온다
        val teams = mvc.perform(get("/api/teams").header("X-Dev-User", mj)).andReturn().response.contentAsString
        val inv = Regex("\"invite\":\"([0-9a-f]+)\"").find(teams)!!.groupValues[1]
        mvc.perform(get("/api/invites/$inv")).andExpect(status().isOk).andExpect(jsonPath("$.state").value("OPEN")) // 로그인 없이 미리 보기
        mvc.perform(post("/api/invites/$inv/join").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content("""{"writtenName":"하린"}""")).andExpect(status().isOk)
        val pending = mvc.perform(get("/api/teams/$t/pending").header("X-Dev-User", mj)).andExpect(status().isOk).andReturn().response.contentAsString
        val m = Regex("\"id\":(\\d+)").find(pending)!!.groupValues[1]
        mvc.perform(post("/api/teams/$t/members/$m/approve").header("X-Dev-User", mj).contentType(MediaType.APPLICATION_JSON).content("""{"chatName":"하린"}""")).andExpect(status().isOk)
        val kakao = File("../fixtures/kakao/android_ko.txt").readText()
        mvc.perform(post("/api/teams/$t/uploads/kakao").header("X-Dev-User", hr).contentType(MediaType.TEXT_PLAIN).content(kakao)).andExpect(status().isBadRequest) // 동의 없음
        mvc.perform(post("/api/teams/$t/uploads/kakao?consent=upload-2026-12").header("X-Dev-User", hr).contentType(MediaType.TEXT_PLAIN).content(kakao)).andExpect(status().isConflict) // 단톡 고지 전
        mvc.perform(post("/api/teams/$t/noticed").header("X-Dev-User", hr)).andExpect(status().isForbidden)
        mvc.perform(post("/api/teams/$t/noticed").header("X-Dev-User", mj)).andExpect(status().isOk)
        db.sql("update team set noticed_at = now() - interval '7 hours' where id = ?").param(t.toLong()).update()
        mvc.perform(post("/api/teams/$t/uploads/kakao?consent=upload-2026-12").header("X-Dev-User", hr).contentType(MediaType.TEXT_PLAIN).content(kakao))
            .andExpect(status().isOk).andExpect(jsonPath("$.added").value(7))
        // B2 정리는 백그라운드로: 시작하면 바로 돌려주고, 진행을 물어보면 끝난 상태가 된다
        mvc.perform(post("/api/teams/$t/summarize").header("X-Dev-User", hr)).andExpect(status().isOk).andExpect(jsonPath("$.id").exists())
        var job = ""
        repeat(50) { if (!job.contains("\"status\":\"RUNNING\"") && job.isNotEmpty()) return@repeat; Thread.sleep(200)
            job = mvc.perform(get("/api/teams/$t/summarize").header("X-Dev-User", hr)).andReturn().response.contentAsString }
        assert(!job.contains("\"status\":\"RUNNING\"")) { job }
        assert(job.contains("\"total\":7")) { job }
        // 진행이 10분 넘게 멈춘 작업은 실패로 보이고, 새로 시작할 수 있다
        db.sql("insert into summarize_job(team_id, beat) values (?, now() - interval '11 minutes')").param(t.toLong()).update()
        mvc.perform(get("/api/teams/$t/summarize").header("X-Dev-User", hr)).andExpect(jsonPath("$.status").value("FAILED"))
        val stuck = db.sql("select max(id) from summarize_job where team_id = ?").param(t.toLong()).query(Long::class.java).single()
        mvc.perform(post("/api/teams/$t/summarize").header("X-Dev-User", hr)).andExpect(status().isOk)
        assert(db.sql("select max(id) from summarize_job where team_id = ?").param(t.toLong()).query(Long::class.java).single() > stuck)
        mvc.perform(post("/api/teams/$t/notes").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content("""{"text":"발표는 18일로 해요","author":"하린","topic":"최종 발표일","value":"18일"}""")).andExpect(status().isBadRequest) // 메시지 하나 기록도 동의 필요
        // 메시지 하나 기록: 늦게 말한 값은 반영, 그보다 이른 다른 값은 근거로만(applied=false)
        val note = { v: String, at: String -> """{"text":"발표 $v","author":"하린","topic":"최종 발표일","value":"$v","at":"$at"}""" }
        val now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Seoul")).withSecond(0).withNano(0)
        mvc.perform(post("/api/teams/$t/notes?consent=upload-2026-12").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content(note("18일", now.minusHours(1).toString())))
            .andExpect(status().isOk).andExpect(jsonPath("$.applied").value(true))
        mvc.perform(post("/api/teams/$t/notes?consent=upload-2026-12").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content(note("17일", now.minusHours(3).toString())))
            .andExpect(status().isOk).andExpect(jsonPath("$.applied").value(false))
        // R92: 값에 보이지 않는 글자·줄바꿈은 거절(장부·프롬프트 구조를 흔들지 않게)
        for (bad in listOf("18\\u202E일", "18\\u200B일", "18\\n일")) mvc.perform(post("/api/teams/$t/notes?consent=upload-2026-12").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content(note(bad, now.minusHours(1).toString())))
            .andExpect(status().isBadRequest)
        mvc.perform(post("/api/teams/$t/uploads/kakao?consent=upload-2026-12").header("X-Dev-User", hr).contentType(MediaType.TEXT_PLAIN).content("형식 아님")).andExpect(status().`is`(422)).andExpect(jsonPath("$.code").value("NOT_KAKAO"))
        mvc.perform(post("/api/teams/$t/leave").header("X-Dev-User", mj)).andExpect(status().isConflict) // 마지막 정리 담당
        mvc.perform(get("/api/teams/$t/members").header("X-Dev-User", hr)).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2))
        mvc.perform(get("/api/teams/$t/board").header("X-Dev-User", hr)).andExpect(status().isOk)
        mvc.perform(get("/api/teams/$t/members").header("X-Dev-User", hr)).andExpect(jsonPath("$[0].userId").doesNotExist())
        mvc.perform(get("/api/teams").header("X-Dev-User", hr)).andExpect(jsonPath("$[0].name").value("t"))
        mvc.perform(get("/api/teams/$t/plan").header("X-Dev-User", hr)).andExpect(jsonPath("$.plan").value("FREE")).andExpect(jsonPath("$.used").value(1)).andExpect(jsonPath("$.billing").value(false))
        db.sql("insert into decision(team_id, topic, topic_norm, value, status) values (?, '발표일', '발표일', '18일', 'AI_CONFIDENT')").param(t.toLong()).update()
        mvc.perform(post("/api/teams/$t/ask").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content("""{"question":"발표 언제?"}"""))
            .andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("DKU"))))
        mvc.perform(post("/api/invites/$inv/join").header("X-Dev-User", hr).contentType(MediaType.APPLICATION_JSON).content("{깨진")).andExpect(status().isBadRequest)
    }

    @Test
    fun `문제 신고는 팀원만, 같은 신고는 하나로, 정리 담당이 닫는다`() {
        val mj = user("민재"); val out = user("밖")
        val t = Regex("\\d+").find(mvc.perform(post("/api/teams").header("X-Dev-User", mj).contentType(MediaType.APPLICATION_JSON)
            .content("""{"name":"t","creatorName":"민재","endsOn":"${java.time.LocalDate.now().plusMonths(3)}"}""")).andReturn().response.contentAsString)!!.value
        val d = db.sql("insert into decision(team_id, topic, topic_norm, value, status) values (?, '발표일', '발표일', '18일', 'AI_CONFIDENT') returning id").param(t.toLong()).query(Long::class.java).single()
        val body = """{"kind":"PRIVACY","note":"전화번호가 보여요"}"""
        mvc.perform(post("/api/teams/$t/decisions/$d/reports").header("X-Dev-User", out).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden)
        repeat(2) { mvc.perform(post("/api/teams/$t/decisions/$d/reports").header("X-Dev-User", mj).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk) }
        mvc.perform(post("/api/teams/$t/decisions/$d/reports").header("X-Dev-User", mj).contentType(MediaType.APPLICATION_JSON).content("""{"kind":"X"}""")).andExpect(status().isBadRequest)
        mvc.perform(post("/api/teams/$t/decisions/$d/reports").header("X-Dev-User", mj).contentType(MediaType.APPLICATION_JSON).content("""{"kind":"PRIVACY"}"""))
        assertEquals("전화번호가 보여요", db.sql("select note from decision_report where decision_id = ?").param(d).query(String::class.java).single()) // 빈 메모로 덮지 않음

        val list = mvc.perform(get("/api/teams/$t/reports").header("X-Dev-User", mj)).andExpect(jsonPath("$.length()").value(1)).andReturn().response.contentAsString
        val r = Regex("\"id\":(\\d+)").find(list)!!.groupValues[1]
        mvc.perform(post("/api/teams/$t/reports/$r/resolve").header("X-Dev-User", mj)).andExpect(status().isOk)
        mvc.perform(post("/api/teams/$t/reports/$r/resolve").header("X-Dev-User", mj)).andExpect(status().isBadRequest)
        mvc.perform(get("/api/teams/$t/reports").header("X-Dev-User", mj)).andExpect(jsonPath("$.length()").value(0))
        db.sql("update team set ends_on = current_date - 40 where id = ?").param(t.toLong()).update()
        retention.purge(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")))
        assertEquals("", db.sql("select note from decision_report where decision_id = ?").param(d).query(String::class.java).single()) // 보관 기간 뒤 메모도 비움
    }

    @Test
    fun `가입 없이 열람·삭제 요청, 기한 10일, 같은 메일 하루 3번`() {
        val mail = "p${System.nanoTime()}@ex.test"
        val body = """{"kind":"DELETE","name":"지우","contact":"$mail","teamHint":"캡스톤 3조","chatName":"지우","detail":"제 메시지를 지워 주세요"}"""
        repeat(3) {
            mvc.perform(post("/api/data-requests").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk).andExpect(jsonPath("$.dueOn").value(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(10).toString()))
        }
        mvc.perform(post("/api/data-requests").contentType(MediaType.APPLICATION_JSON).content(body.uppercase().replace("DELETE", "DELETE"))).andExpect(status().isBadRequest)
        mvc.perform(post("/api/data-requests").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict)
        mvc.perform(post("/api/data-requests").contentType(MediaType.APPLICATION_JSON).content(body.replace(mail, mail.uppercase().replace("@", "+x@")))).andExpect(status().isConflict) // 대소문자·+태그도 같은 메일
        mvc.perform(post("/api/data-requests").contentType(MediaType.APPLICATION_JSON).content(body.replace(mail, "n${System.nanoTime()}@ex.test").replace("지우\",\"contact", "지\\u0000우\",\"contact"))).andExpect(status().isBadRequest)
        mvc.perform(post("/api/data-requests").contentType(MediaType.APPLICATION_JSON).content(body.replace(mail, "메일아님"))).andExpect(status().isBadRequest)
    }
}
