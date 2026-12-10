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
    fun `카카오는 state가 맞아야 하고, 같은 회원번호는 같은 계정`() {
        val go = mvc.perform(get("/api/auth/kakao")).andExpect(status().isFound).andReturn().response
        val state = assertNotNull(go.getCookie("tl_oauth_state")).value
        mvc.perform(get("/api/auth/kakao/callback").param("code", "good").param("state", "other").cookie(Cookie("tl_oauth_state", state))).andExpect(status().isForbidden)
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
}
