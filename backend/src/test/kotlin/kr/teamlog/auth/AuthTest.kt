package kr.teamlog.auth

import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@SpringBootTest(properties = ["KAKAO_REST_KEY=test-key"])
@AutoConfigureMockMvc
@Testcontainers
class AuthTest {
    companion object {
        @Container @ServiceConnection @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
        val sent = mutableListOf<Pair<String, String>>()
    }

    @TestConfiguration
    class Fakes {
        @Bean fun mail() = MailSender { to, _, body -> sent += to to body }
        @Bean fun kakao() = KakaoApi { code, _ -> if (code == "good") "12345" to "민재" else throw IllegalStateException("카카오 로그인에 실패했어요") }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var db: org.springframework.jdbc.core.simple.JdbcClient
    @Autowired lateinit var members: kr.teamlog.team.MembershipService

    private fun login(mail: String): Cookie {
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}""")).andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        val res = mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isOk).andReturn().response
        return Cookie("tl_session", res.getCookie("tl_session")!!.value)
    }

    @Test
    fun `새 계정은 필수 동의 전에는 팀 API가 428, 동의하면 된다`() {
        val c = login("c${System.nanoTime()}@ex.test")
        mvc.perform(get("/api/teams").cookie(c)).andExpect(status().`is`(428))
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isOk).andExpect(jsonPath("$.agreed").value(false))
        mvc.perform(post("/api/auth/consent").cookie(c).contentType(MediaType.APPLICATION_JSON).content("""{"age14":true,"terms":true,"privacy":true}""")).andExpect(status().isBadRequest)
        mvc.perform(post("/api/auth/consent").cookie(c).contentType(MediaType.APPLICATION_JSON).content("""{"age14":true,"terms":true,"privacy":true,"overseas":true}""")).andExpect(status().isOk)
        mvc.perform(get("/api/teams").cookie(c)).andExpect(status().isOk)
    }

    @Test
    fun `탈퇴하면 팀에서 나가고 세션과 메일이 지워지며, 혼자 정리 담당인 팀이 있으면 막는다`() {
        val mail = "w${System.nanoTime()}@ex.test"
        val c = login(mail)
        mvc.perform(post("/api/auth/consent").cookie(c).contentType(MediaType.APPLICATION_JSON).content("""{"age14":true,"terms":true,"privacy":true,"overseas":true}""")).andExpect(status().isOk)
        val me = db.sql("select id from app_user where email = ?").param(mail).query(Long::class.java).single()
        val team = members.createTeam("탈퇴 시험", me, "민재", java.time.LocalDate.now().plusMonths(4))
        val other = db.sql("insert into app_user(email, display_name) values (?, 'o') returning id").param("o${System.nanoTime()}@ex.test").query(Long::class.java).single()
        members.requestJoin(team, other, "서연")
        val m = db.sql("select id from team_member where team_id = ? and user_id = ?").params(team, other).query(Long::class.java).single()
        members.approve(team, me, m, "서연")
        mvc.perform(post("/api/auth/withdraw").cookie(c)).andExpect(status().isConflict)
        assertEquals(listOf(team), members.withdrawBlockers(me).map { it["id"] })
        db.sql("update team_member set role = 'ORGANIZER' where team_id = ? and user_id = ?").params(team, other).update()
        assertEquals(emptyList(), members.withdrawBlockers(me))
        mvc.perform(post("/api/auth/withdraw").cookie(c)).andExpect(status().isNoContent)
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isUnauthorized)
        assertEquals(0L, db.sql("select count(*) from app_user where email = ?").param(mail).query(Long::class.java).single())
        assertEquals("LEFT", db.sql("select status from team_member where team_id = ? and user_id = ?").params(team, me).query(String::class.java).single())
        // 혼자 남은 팀은 7일 뒤 삭제 예약, 탈퇴한 사람의 세션은 다시 살아나지 않는다
        val mail2 = "s${System.nanoTime()}@ex.test"
        val c2 = login(mail2)
        mvc.perform(post("/api/auth/consent").cookie(c2).contentType(MediaType.APPLICATION_JSON).content("""{"age14":true,"terms":true,"privacy":true,"overseas":true}""")).andExpect(status().isOk)
        val solo = members.createTeam("혼자", db.sql("select id from app_user where email = ?").param(mail2).query(Long::class.java).single(), "나", java.time.LocalDate.now().plusMonths(4))
        mvc.perform(post("/api/auth/withdraw").cookie(c2)).andExpect(status().isNoContent)
        assertEquals(true, db.sql("select deletion_scheduled_at is not null from team where id = ?").param(solo).query(Boolean::class.java).single())
    }


    @Test
    fun `메일 코드로 로그인, 틀리면 다섯 번까지, 로그아웃하면 세션 끝`() {
        val mail = "u${System.nanoTime()}@ex.test"
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized)
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":" ${mail.uppercase()} "}""")).andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        val wrong = if (code == "000000") "111111" else "000000"
        mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$wrong"}""")).andExpect(status().isBadRequest)
        val res = mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}"""))
            .andExpect(status().isOk).andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("HttpOnly"))).andReturn().response
        val token = assertNotNull(res.getCookie("tl_session")).value
        mvc.perform(get("/api/auth/me").cookie(Cookie("tl_session", token))).andExpect(status().isOk)
        // 한 번 쓴 코드는 다시 못 씀
        mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isBadRequest)
        mvc.perform(post("/api/auth/logout").cookie(Cookie("tl_session", token))).andExpect(status().isNoContent)
        mvc.perform(get("/api/auth/me").cookie(Cookie("tl_session", token))).andExpect(status().isUnauthorized)
        // 다섯 번 틀리면 맞는 코드도 끝
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}""")).andExpect(status().isOk)
        val code2 = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        val bad = if (code2 == "000000") "111111" else "000000"
        repeat(5) { mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$bad"}""")).andExpect(status().isBadRequest) }
        mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code2"}""")).andExpect(status().isBadRequest)
    }

    @Test
    fun `다른 IP에서 남이 다섯 번 틀려도 메일 주인은 맞는 코드로 들어온다`() {
        val mail = "v${System.nanoTime()}@ex.test"
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}""")).andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        val bad = if (code == "000000") "111111" else "000000"
        repeat(5) { mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.9.9.9"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$bad"}""")).andExpect(status().isBadRequest) }
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.9.9.9"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isBadRequest)
        mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isOk)
    }

    @Test
    fun `카카오는 state가 맞아야 하고, 같은 회원번호는 같은 계정`() {
        val go = mvc.perform(get("/api/auth/kakao")).andExpect(status().isFound).andReturn().response
        val state = assertNotNull(go.getCookie("tl_oauth_state")).value
        mvc.perform(get("/api/auth/kakao/callback").param("code", "good").param("state", "other").cookie(Cookie("tl_oauth_state", state)))
            .andExpect(status().isFound).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/login?kakao=fail")) // 오류 JSON 대신 로그인 화면 안내
        // 카카오에서 취소: code 없이 error만 → 로그인 화면으로 돌아와 안내
        mvc.perform(get("/api/auth/kakao/callback").param("error", "access_denied").param("state", state).cookie(Cookie("tl_oauth_state", state)))
            .andExpect(status().isFound).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/login?kakao=cancel"))
        mvc.perform(get("/api/auth/kakao/callback").param("error", "server_error"))
            .andExpect(status().isFound).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/login?kakao=fail"))
        val ids = (1..2).map {
            val t = mvc.perform(get("/api/auth/kakao/callback").param("code", "good").param("state", state).cookie(Cookie("tl_oauth_state", state)))
                .andExpect(status().isFound).andReturn().response.getCookie("tl_session")!!.value
            mvc.perform(get("/api/auth/me").cookie(Cookie("tl_session", t))).andReturn().response.contentAsString
        }
        assertEquals(ids[0], ids[1])
    }

    @Test
    fun `새 코드를 요청해도 먼저 받은 코드가 살아 있고, 끝 점이 붙은 메일도 같은 계정`() {
        val mail = "d${System.nanoTime()}@ex.test"
        fun code() = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        fun login(m: String, c: String) = mvc.perform(post("/api/auth/email/verify").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$m","code":"$c"}"""))
            .andExpect(status().isOk).andReturn().response.getCookie("tl_session")!!.value
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}""")).andExpect(status().isOk)
        val first = code()
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}""")).andExpect(status().isOk)
        val a = mvc.perform(get("/api/auth/me").cookie(Cookie("tl_session", login(mail, first)))).andReturn().response.contentAsString
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail."}""")).andExpect(status().isOk)
        val b = mvc.perform(get("/api/auth/me").cookie(Cookie("tl_session", login("$mail.", code())))).andReturn().response.contentAsString
        assertEquals(a, b)
    }

    private fun start(mail: String, ip: String) = mvc.perform(post("/api/auth/email/start").with { it.remoteAddr = ip; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}"""))

    @Test
    fun `같은 메일은 +태그를 바꿔도 시간당 다섯 번까지만 코드를 보낸다`() {
        val n = System.nanoTime()
        repeat(5) { start("t$n+$it@ex.test", "10.1.1.$it").andExpect(status().isOk) }
        start("t$n+9@ex.test", "10.1.1.9").andExpect(status().isConflict)
        start("o$n@ex.test", "10.1.1.9").andExpect(status().isOk) // 다른 메일은 그대로
    }

    @Test
    fun `메일 하나에 한 시간 스무 번 틀리면 맞는 코드도 막힌다`() {
        val mail = "w${System.nanoTime()}@ex.test"
        start(mail, "10.2.0.1").andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        repeat(20) { db.sql("insert into login_fail(email, ip) values (?, ?)").params(mail, "10.2.1.$it").update() }
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.2.0.1"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isBadRequest)
        db.sql("update login_fail set at = now() - interval '61 minutes' where email = ?").param(mail).update()
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.2.0.1"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isOk)
    }
}
