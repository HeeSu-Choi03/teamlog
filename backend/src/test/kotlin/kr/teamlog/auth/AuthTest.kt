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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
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
    @Autowired lateinit var auth: AuthService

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
        // R140: 돌아올 곳은 쿠키로 이어지고, 이 사이트 밖(//)은 버린다
        assertEquals("/join/abc", mvc.perform(get("/api/auth/kakao").param("next", "/join/abc")).andReturn().response.getCookie("tl_oauth_next")?.value)
        assertEquals("", mvc.perform(get("/api/auth/kakao").param("next", "//evil.test")).andReturn().response.getCookie("tl_oauth_next")?.value)
        mvc.perform(get("/api/auth/kakao/callback").param("error", "access_denied").param("state", state).cookie(Cookie("tl_oauth_state", state), Cookie("tl_oauth_next", "/join/abc")))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/login?kakao=cancel&next=%2Fjoin%2Fabc"))
        mvc.perform(get("/api/auth/kakao/callback").param("code", "good").param("state", state).cookie(Cookie("tl_oauth_state", state), Cookie("tl_oauth_next", "/join/abc")))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/join/abc"))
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
    fun `같은 메일은 +태그를 바꿔도 한 곳에서 시간당 다섯 번, 모두 합쳐 열다섯 번까지만 코드를 보낸다`() {
        val n = System.nanoTime()
        repeat(5) { start("t$n+$it@ex.test", "10.1.1.1").andExpect(status().isOk) }
        start("t$n+9@ex.test", "10.1.1.1").andExpect(status().isConflict)
        start("t$n@ex.test", "10.1.2.1").andExpect(status().isOk) // R113: 남이 다섯 번 채워도 본인은 다른 곳에서 받는다
        repeat(9) { start("t$n@ex.test", "10.1.3.$it").andExpect(status().isOk) }
        start("t$n@ex.test", "10.1.4.1").andExpect(status().isConflict) // 주소 전체 15번
        start("o$n@ex.test", "10.1.1.9").andExpect(status().isOk) // 다른 메일은 그대로
    }

    @Test
    fun `코드 하나는 열 번 틀리면 버리고, 메일 전체는 한 시간 이백 번이 마지막 둑`() {
        val mail = "w${System.nanoTime()}@ex.test"
        start(mail, "10.2.0.1").andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        db.sql("update login_code set attempts = 10 where email = ?").param(mail).update()
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.2.0.1"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isBadRequest)
        db.sql("update login_code set attempts = 0 where email = ?").param(mail).update()
        repeat(19) { db.sql("insert into login_fail(email, ip) values (?, ?)").params(mail, "10.2.1.$it").update() }
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.2.0.1"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isOk) // 예전 20번 잠금은 없음
        start(mail, "10.2.0.1").andExpect(status().isOk)
        val code2 = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        db.sql("insert into login_fail(email, ip) select ?, '10.3.' || g || '.1' from generate_series(1, 200) g").param(mail).update()
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.2.0.1"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code2"}""")).andExpect(status().isBadRequest)
        db.sql("update login_fail set at = now() - interval '61 minutes' where email = ?").param(mail).update()
        mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = "10.2.0.1"; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code2"}""")).andExpect(status().isOk)
    }

    @Test
    fun `약관 판이 바뀌면 다시 동의해야 한다`() {
        val u = db.sql("insert into app_user(email, display_name) values (?, 'x') returning id").param("tv${System.nanoTime()}@ex.test").query(Long::class.java).single()
        auth.consent(u, true, true, true, true, false)
        assertTrue(auth.agreed(u) && auth.account(u).agreed)
        db.sql("update app_user set terms_version = 'old' where id = ?").param(u).update()
        assertFalse(auth.agreed(u) || auth.account(u).agreed)
    }

    @Test
    fun `새로 메일로 로그인하면 같은 브라우저의 옛 세션은 끝난다`() {
        val n = System.nanoTime()
        val old = login("a$n@ex.test")
        val mail = "b$n@ex.test"
        mvc.perform(post("/api/auth/email/start").contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail"}""")).andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        mvc.perform(post("/api/auth/email/verify").cookie(old).contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isOk)
        mvc.perform(get("/api/auth/me").cookie(old)).andExpect(status().isUnauthorized)
    }

    private fun loginFrom(mail: String, ip: String): String {
        start(mail, ip).andExpect(status().isOk)
        val code = Regex("\\d{6}").find(sent.last { it.first == mail }.second)!!.value
        return mvc.perform(post("/api/auth/email/verify").with { it.remoteAddr = ip; it }.contentType(MediaType.APPLICATION_JSON).content("""{"email":"$mail","code":"$code"}""")).andExpect(status().isOk)
            .andReturn().response.getCookie("tl_session")!!.value
    }
    private fun userId(mail: String) = db.sql("select id from app_user where email = ?").param(mail).query(Long::class.java).single()
    private fun memberOf(team: Long, user: Long) = db.sql("select id from team_member where team_id = ? and user_id = ?").params(team, user).query(Long::class.java).single()
    private fun newUser(n: String) = db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$n${System.nanoTime()}@ex.test", n).query(Long::class.java).single()

    @Test
    fun `마지막 팀원이 탈퇴하면 팀 삭제가 예약되고 대기 요청은 거절되며, 푸시·할 일·이전 팀 이름·세션도 정리된다`() {
        val mail = "wd${System.nanoTime()}@ex.test"
        val token = loginFrom(mail, "10.7.1.1")
        val a = userId(mail)
        val team = members.createTeam("마지막", a, "민재", java.time.LocalDate.now().plusMonths(4))
        val pending = newUser("대기")
        members.requestJoin(team, pending, "대기")
        val myMember = memberOf(team, a)
        db.sql("insert into push_subscription(user_id, endpoint, p256dh, auth) values (?, ?, 'p', 'a')").params(a, "e-$mail").update()
        db.sql("insert into todo(team_id, task, owner_id, done) values (?, '진행 중', ?, false), (?, '끝난 일', ?, true)").params(team, myMember, team, myMember).update()
        // 먼저 나간 팀에 남은 내 이름
        val boss = newUser("팀장")
        val old = members.createTeam("이전", boss, "팀장", java.time.LocalDate.now().plusMonths(4))
        members.requestJoin(old, a, "하린")
        members.approve(old, boss, memberOf(old, a), "하린")
        db.sql("update team_member set status = 'LEFT' where team_id = ? and user_id = ?").params(old, a).update()

        auth.withdraw(a)

        val days = db.sql("select extract(epoch from deletion_scheduled_at - now()) / 86400 from team where id = ?").param(team).query(Double::class.java).single()
        assert(days in 6.9..7.0) { days }
        assertEquals("REJECTED", db.sql("select status from team_member where team_id = ? and user_id = ?").params(team, pending).query(String::class.java).single())
        assertEquals(0L, db.sql("select count(*) from push_subscription where user_id = ?").param(a).query(Long::class.java).single())
        assertEquals(1L, db.sql("select count(*) from todo where team_id = ? and owner_id is null and not done").param(team).query(Long::class.java).single())
        assertEquals(1L, db.sql("select count(*) from todo where team_id = ? and owner_id = ? and done").params(team, myMember).query(Long::class.java).single()) // 끝낸 일은 그대로
        assertEquals("탈퇴한 팀원", db.sql("select written_name from team_member where team_id = ? and user_id = ?").params(old, a).query(String::class.java).single())
        assertEquals(null, auth.userOf(token))
        assertEquals(0L, db.sql("select count(*) from login_code where email = ?").param(mail).query(Long::class.java).single())
        // 같은 메일로 다시 가입하면 새 계정
        loginFrom(mail, "10.7.1.2")
        assert(userId(mail) != a)
    }

    @Test
    fun `끝났거나 삭제 예약된 팀은 마지막 정리 담당도 탈퇴할 수 있다, 진행 중인 팀은 막는다`() {
        val boss = newUser("팀장")
        fun teamWithMember(): Long {
            val team = members.createTeam("둘", boss, "팀장", java.time.LocalDate.now().plusMonths(4))
            val m = newUser("팀원")
            members.requestJoin(team, m, "팀원")
            members.approve(team, boss, memberOf(team, m), "팀원")
            return team
        }
        val live = teamWithMember()
        assertFailsWith<IllegalStateException> { auth.withdraw(boss) } // 진행 중이면 넘기기 전엔 못 나감
        val ended = teamWithMember()
        db.sql("update team set ends_on = ? where id = ?").params(java.time.LocalDate.now().minusDays(1), ended).update()
        val doomed = teamWithMember()
        db.sql("update team set deletion_scheduled_at = now() + interval '3 days' where id = ?").param(doomed).update()
        db.sql("update team set ends_on = ? where id = ?").params(java.time.LocalDate.now().plusMonths(4), live).update()
        db.sql("update team_member set role = 'ORGANIZER' where team_id = ? and user_id <> ?").params(live, boss).update() // 진행 중 팀은 넘긴 뒤
        auth.withdraw(boss)
        listOf(live, ended, doomed).forEach {
            assertEquals("LEFT", db.sql("select status from team_member where team_id = ? and user_id = ?").params(it, boss).query(String::class.java).single())
        }
    }
}
