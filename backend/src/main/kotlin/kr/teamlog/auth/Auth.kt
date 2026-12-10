package kr.teamlog.auth

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** 메일 보내기. ponytail: 발송 서비스가 정해지기 전에는 로그로만(아래 기본 구현), 정해지면 이 인터페이스 구현 하나 추가 */
fun interface MailSender { fun send(to: String, subject: String, body: String) }

/** 설정(키 등)이 아직 없어 쓸 수 없는 기능: 503 */
class NotReady(message: String) : RuntimeException(message)

/** 카카오 인가 코드 → (카카오 회원번호, 닉네임) */
fun interface KakaoApi { fun user(code: String, redirectUri: String): Pair<String, String?> }

class KakaoRestApi(private val restKey: String, private val secret: String) : KakaoApi {
    private val http = RestClient.builder().requestFactory(kr.teamlog.ingest.timeouts()).build()
    override fun user(code: String, redirectUri: String): Pair<String, String?> {
        val form = LinkedMultiValueMap<String, String>().apply {
            add("grant_type", "authorization_code"); add("client_id", restKey); add("redirect_uri", redirectUri); add("code", code)
            if (secret.isNotBlank()) add("client_secret", secret)
        }
        val token = http.post().uri("https://kauth.kakao.com/oauth/token")
            .contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED).body(form)
            .retrieve().body(Map::class.java)?.get("access_token") as? String ?: throw IllegalStateException("카카오 로그인에 실패했어요")
        val me = http.get().uri("https://kapi.kakao.com/v2/user/me").header("Authorization", "Bearer $token").retrieve().body(Map::class.java)
            ?: throw IllegalStateException("카카오 로그인에 실패했어요")
        val nick = ((me["properties"] as? Map<*, *>)?.get("nickname") as? String)
        return (me["id"] ?: throw IllegalStateException("카카오 로그인에 실패했어요")).toString() to nick
    }
}

@Configuration
class AuthBeans {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    @Bean @ConditionalOnMissingBean
    fun mailSender(env: org.springframework.core.env.Environment): MailSender {
        val local = env.acceptsProfiles(org.springframework.core.env.Profiles.of("local"))
        // 운영에서는 코드가 로그에 남지 않게 받는 사람만. 개발(local)에서는 코드를 보고 로그인할 수 있게 본문까지
        return MailSender { to, subject, body -> if (local) log.info("메일(개발) to={} {}\n{}", to, subject, body) else log.warn("메일 발송 서비스 없음: to={} {}", to.substringAfter('@'), subject) }
    }

    @Bean @ConditionalOnMissingBean
    fun kakaoApi(@Value("\${KAKAO_REST_KEY:}") key: String, @Value("\${KAKAO_CLIENT_SECRET:}") secret: String): KakaoApi =
        if (key.isBlank()) KakaoApi { _, _ -> throw NotReady("카카오 로그인은 준비 중이에요. 메일로 로그인해 주세요") } else KakaoRestApi(key, secret)
}

@Service
class AuthService(private val db: JdbcClient, private val mail: MailSender, private val kakao: KakaoApi) {
    private val random = SecureRandom()
    private val email = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun norm(s: String) = s.trim().lowercase()

    /** 인증 코드를 메일로 보낸다. 같은 메일은 한 시간에 5번까지 */
    @Transactional
    fun startEmail(address: String) {
        val to = norm(address)
        require(email.matches(to) && to.length <= 200) { "메일 주소를 확인해 주세요" }
        db.sql("select pg_advisory_xact_lock(hashtext(?))").param("login:$to").query { _, _ -> 1 }.list()
        val recent = db.sql("select count(*) from login_code where email = ? and created_at > now() - interval '1 hour'").param(to).query(Long::class.java).single()
        check(recent < 5) { "인증 코드를 너무 자주 요청했어요. 잠시 뒤 다시 해 주세요" }
        val code = "%06d".format(random.nextInt(1_000_000))
        db.sql("insert into login_code(email, code_hash, expires_at) values (?, ?, now() + interval '10 minutes')").params(to, sha("$to:$code")).update()
        mail.send(to, "팀로그 인증 코드", "인증 코드: $code\n10분 안에 입력해 주세요. 요청한 적이 없으면 이 메일은 무시해 주세요.")
    }

    /** 가장 최근 코드와 맞춰 보고 맞으면 세션 토큰. 틀리면 그 코드의 시도 수를 올린다(5번이면 끝) */
    @Transactional(noRollbackFor = [IllegalArgumentException::class])
    fun verifyEmail(address: String, code: String): String {
        val to = norm(address)
        db.sql("select pg_advisory_xact_lock(hashtext(?))").param("login:$to").query { _, _ -> 1 }.list()
        val row = db.sql("select id, code_hash, attempts from login_code where email = ? and used_at is null and expires_at > now() order by created_at desc limit 1")
            .param(to).query { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getInt(3)) }.list().firstOrNull()
        require(row != null && row.third < 5) { "인증 코드가 만료됐어요. 새 코드를 받아 주세요" }
        val ok = MessageDigest.isEqual(row.second.toByteArray(), sha("$to:${code.trim()}").toByteArray())
        if (!ok) {
            db.sql("update login_code set attempts = attempts + 1 where id = ?").param(row.first).update()
            throw IllegalArgumentException("인증 코드가 맞지 않아요")
        }
        db.sql("update login_code set used_at = now() where id = ?").param(row.first).update()
        val user = db.sql("""insert into app_user(email, display_name) values (?, ?)
                             on conflict (email) do update set email = excluded.email returning id""")
            .params(to, to.substringBefore('@').take(30)).query(Long::class.java).single()
        return newSession(user)
    }

    /** 카카오 인가 코드로 로그인. 처음이면 계정을 만든다 */
    @Transactional
    fun kakaoLogin(code: String, redirectUri: String): String {
        val (id, nick) = kakao.user(code, redirectUri)
        val user = db.sql("""insert into app_user(kakao_id, display_name) values (?, ?)
                             on conflict (kakao_id) do update set kakao_id = excluded.kakao_id returning id""")
            .params(id, (nick ?: "카카오 사용자").take(30)).query(Long::class.java).single()
        return newSession(user)
    }

    private fun newSession(user: Long): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        db.sql("insert into login_session(token_hash, user_id, expires_at) values (?, ?, now() + interval '30 days')").params(sha(token), user).update()
        return token
    }

    fun userOf(token: String): Long? =
        db.sql("select user_id from login_session where token_hash = ? and expires_at > now()").param(sha(token)).query(Long::class.java).list().firstOrNull()

    fun logout(token: String) { db.sql("delete from login_session where token_hash = ?").param(sha(token)).update() }

    fun state(): String = ByteArray(16).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
}
