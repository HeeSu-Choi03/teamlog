package kr.teamlog.auth

import kr.teamlog.ledger.lockTeam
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
/** 로그인은 했지만 약관 동의 전: 화면은 동의 화면으로 보낸다(428) */
class NeedConsent : RuntimeException("시작하기 전에 약관에 동의해 주세요")

const val TERMS_VERSION = "2026-12"

data class Account(val name: String, val email: String?, val kakao: Boolean, val marketing: Boolean, val agreed: Boolean)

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
            .retrieve().body(Map::class.java)?.get("access_token") as? String ?: throw IllegalStateException("카카오 로그인을 마치지 못했어요. 다시 해 주세요")
        val me = http.get().uri("https://kapi.kakao.com/v2/user/me").header("Authorization", "Bearer $token").retrieve().body(Map::class.java)
            ?: throw IllegalStateException("카카오 로그인을 마치지 못했어요. 다시 해 주세요")
        val nick = ((me["properties"] as? Map<*, *>)?.get("nickname") as? String)
        return (me["id"] ?: throw IllegalStateException("카카오 로그인을 마치지 못했어요. 다시 해 주세요")).toString() to nick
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
class AuthService(private val db: JdbcClient, private val mail: MailSender, private val kakao: KakaoApi, private val members: kr.teamlog.team.MembershipService,
                  @Value("\${TEAMLOG_CODE_PEPPER:}") private val pepper: String = "") {
    private val random = SecureRandom()
    private val email = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    /** R171: 6자리 코드는 서버 비밀로 HMAC(DB만 새면 100만 가지를 바로 대 볼 수 없게). 비밀이 없으면(로컬) 예전처럼 */
    private fun codeHash(s: String) = if (pepper.isBlank()) sha(s) else
        javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(pepper.toByteArray(), "HmacSHA256")) }
            .doFinal(s.toByteArray()).joinToString("") { "%02x".format(it) }
    /** 같은 메일을 같은 계정으로: 공백·대소문자·유니코드 정규화(NFC)·끝 점·한글 도메인(punycode)을 맞춘다. +태그는 다른 주소로 둔다 */
    fun norm(s: String): String {
        val t = java.text.Normalizer.normalize(s.trim(), java.text.Normalizer.Form.NFC).lowercase().trimEnd('.')
        val at = t.lastIndexOf('@')
        if (at <= 0) return t
        val domain = runCatching { java.net.IDN.toASCII(t.substring(at + 1)) }.getOrDefault(t.substring(at + 1)).lowercase()
        return t.substring(0, at) + "@" + domain
    }
    /** 요청 한도는 +태그도 같은 사람으로 */
    private fun limitKey(mail: String) = mail.replace(Regex("\\+[^@]*@"), "@")

    /** 인증 코드를 메일로 보낸다. 같은 메일은 한 시간에 5번까지 */
    @Transactional
    fun startEmail(address: String, ip: String = "") {
        val to = norm(address)
        require(email.matches(to) && to.length <= 200) { "메일 주소를 확인해 주세요" }
        val key = limitKey(to)
        db.sql("select pg_advisory_xact_lock(1, hashtext(?))").param("login:$key").query { _, _ -> 1 }.list() // R89: 두 정수 키라 팀 잠금(bigint 하나)과 겹치지 않는다
        // R89: 같은 IP의 다른 메일 요청이 동시에 와도 IP 한도를 넘지 않게(메일 잠금 다음에만 잡아 교착 없음)
        if (ip.isNotBlank()) db.sql("select pg_advisory_xact_lock(2, hashtext(?))").param(ip).query { _, _ -> 1 }.list()
        // 메일 폭탄 막기: 같은 주소(+태그 무시)를 같은 IP에서 시간당 5번, 주소 전체로는 15번, 같은 IP 시간당 20번
        // R113: 주소만으로 세면 남이 5번 요청해 그 사람을 한 시간 동안 못 들어오게 만들 수 있어, 다른 곳에서 오는 요청은 따로 센다
        // ponytail: 프록시 뒤면 X-Forwarded-For를 믿게 설정해야 IP가 맞음. 여러 IP로 15번을 채우면 여전히 막힌다
        val recent = db.sql("select count(*) filter (where ip = ?), count(*) from login_code where regexp_replace(email, '\\+[^@]*@', '@') = ? and created_at > now() - interval '1 hour'")
            .params(ip, key).query { rs, _ -> if (rs.getLong(1) < 5 && rs.getLong(2) < 15) 0L else 5L }.single()
        val fromIp = if (ip.isBlank()) 0L else db.sql("select count(*) from login_code where ip = ? and created_at > now() - interval '1 hour'").param(ip).query(Long::class.java).single()
        check(recent < 5 && fromIp < 20) { "인증 코드를 너무 자주 요청했어요. 이미 받은 코드를 넣거나 한 시간 뒤 다시 받아 주세요" }
        val code = "%06d".format(random.nextInt(1_000_000))
        db.sql("insert into login_code(email, code_hash, expires_at, ip) values (?, ?, now() + interval '10 minutes', ?)").params(to, codeHash("$to:$code"), ip).update()
        // R70: 메일은 커밋 뒤에(메일 서버가 느려도 잠금·DB 연결을 쥐고 있지 않게)
        val send = {
            try { mail.send(to, "팀로그 인증 코드", "인증 코드: $code\n10분 안에 입력해 주세요. 요청한 적이 없으면 이 메일은 무시해 주세요.") }
            catch (e: RuntimeException) {
                org.slf4j.LoggerFactory.getLogger(AuthService::class.java).warn("인증 메일 실패: {}", e.javaClass.simpleName)
                throw NotReady("메일을 보내지 못했어요. 잠시 뒤 다시 해 주세요") // 503: 우리 쪽 장애
            }
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(object : org.springframework.transaction.support.TransactionSynchronization {
                override fun afterCommit() = send()
            })
        else send()
    }

    /**
     * 아직 유효한 코드 중 하나와 맞으면 세션 토큰(남이 새 코드를 요청해도 내가 받은 코드가 죽지 않게).
     * 틀린 횟수: 같은 메일·같은 IP 15분에 5번, 코드 하나에 10번(넘으면 그 코드만 버림, 새 코드를 받으면 된다),
     * 메일 전체 한 시간 200번은 마지막 둑(R87: 메일 주소만 알면 남이 로그인을 막던 20번 잠금을 코드 단위로 옮김).
     * 코드는 한 시간에 다섯 개까지라 추측은 시간당 50번 안쪽. ponytail: IP가 아주 많은 공격자는 200번 둑으로 잠글 수 있다, 막으려면 캡차
     */
    @Transactional(noRollbackFor = [IllegalArgumentException::class])
    fun verifyEmail(address: String, code: String, ip: String = ""): String {
        val to = norm(address)
        db.sql("select pg_advisory_xact_lock(1, hashtext(?))").param("login:$to").query { _, _ -> 1 }.list()
        val rows = db.sql("select id, code_hash from login_code where email = ? and used_at is null and expires_at > now() and attempts < 10 order by created_at desc")
            .param(to).query { rs, _ -> rs.getLong(1) to rs.getString(2) }.list()
        val mine = db.sql("select count(*) from login_fail where email = ? and ip = ? and at > now() - interval '15 minutes'").params(to, ip).query(Long::class.java).single()
        require(mine < 5) { "코드를 너무 많이 틀렸어요. 15분 뒤 새 코드를 받아 주세요" }
        val all = db.sql("select count(*) from login_fail where email = ? and at > now() - interval '1 hour'").param(to).query(Long::class.java).single()
        require(all < 200) { "이 메일로 코드를 너무 많이 틀렸어요. 한 시간 뒤 새 코드를 받아 주세요" }
        require(rows.isNotEmpty()) { "코드가 맞지 않거나 시간이 지났어요. 가장 최근 메일의 코드를 넣거나 새 코드를 받아 주세요" } // R131: 코드가 있는지 없는지 문구로 알 수 없게
        val given = codeHash("$to:${code.trim()}").toByteArray()
        val hit = rows.firstOrNull { MessageDigest.isEqual(it.second.toByteArray(), given) }
        if (hit == null) {
            // 한 번 틀리면 살아 있는 코드 모두에 한 번(추측은 모든 코드와 맞춰 보므로)
            db.sql("update login_code set attempts = attempts + 1 where id = any(?)").param(rows.map { it.first }.toTypedArray()).update()
            db.sql("insert into login_fail(email, ip) values (?, ?)").params(to, ip).update()
            throw IllegalArgumentException("코드가 맞지 않거나 시간이 지났어요. 가장 최근 메일의 코드를 넣거나 새 코드를 받아 주세요")
        }
        db.sql("update login_code set used_at = now() where email = ? and used_at is null").param(to).update() // 남은 코드도 끝
        val user = db.sql("""insert into app_user(email, display_name, agreed_at) values (?, ?, null)
                             on conflict (email) do update set email = excluded.email returning id""")
            .params(to, to.substringBefore('@').take(30)).query(Long::class.java).single()
        return newSession(user)
    }

    /** 카카오 인가 코드로 로그인. 처음이면 계정을 만든다. 카카오 호출 동안 트랜잭션을 잡지 않는다(R70) */
    fun kakaoLogin(code: String, redirectUri: String): String {
        val (id, nick) = kakao.user(code, redirectUri)
        val user = db.sql("""insert into app_user(kakao_id, display_name, agreed_at) values (?, ?, null)
                             on conflict (kakao_id) do update set kakao_id = excluded.kakao_id returning id""")
            .params(id, (nick ?: "카카오 계정").take(30)).query(Long::class.java).single()
        return newSession(user)
    }

    private fun newSession(user: Long): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        db.sql("insert into login_session(token_hash, user_id, expires_at) values (?, ?, now() + interval '30 days')").params(sha(token), user).update()
        return token
    }

    fun userOf(token: String): Long? =
        db.sql("select s.user_id from login_session s join app_user u on u.id = s.user_id where s.token_hash = ? and s.expires_at > now() and u.deleted_at is null")
            .param(sha(token)).query(Long::class.java).list().firstOrNull()

    /** R87: 지금 약관 판에 동의했어야 동의한 것(판이 바뀌면 다시 묻는다) */
    fun agreed(user: Long): Boolean =
        db.sql("select agreed_at is not null and terms_version = ? from app_user where id = ?").params(TERMS_VERSION, user).query(Boolean::class.java).list().firstOrNull() ?: false

    fun account(user: Long): Account = db.sql("select display_name, email, kakao_id is not null, marketing, agreed_at is not null and terms_version = ? from app_user where id = ?")
        .params(TERMS_VERSION, user).query { rs, _ -> Account(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4), rs.getBoolean(5)) }.single()

    /** A3: 필수 넷(만 14세, 이용약관, 개인정보 수집·이용, 국외 이전) + 선택(새 기능 소식) */
    fun consent(user: Long, age14: Boolean, terms: Boolean, privacy: Boolean, overseas: Boolean, marketing: Boolean) {
        require(age14 && terms && privacy && overseas) { "필수 항목에 모두 동의해 주세요" }
        db.sql("update app_user set agreed_at = now(), terms_version = ?, marketing = ? where id = ?").params(TERMS_VERSION, marketing, user).update()
    }

    /**
     * P3 탈퇴: 모든 팀에서 나가고(맡은 할 일은 담당 없음) 세션·로그인 수단·이름을 지운다. 올린 대화는 팀의 기록이라 남는다(빼려면 먼저 '내 메시지 빼기').
     * 다른 팀원이 있는 팀의 유일한 정리 담당이면 넘긴 뒤에.
     */
    @Transactional
    fun withdraw(user: Long) {
        // R89: 계정 행을 먼저 잠가 기기 등록(push subscribe의 for share)과 겹쳐도 구독이 남지 않게
        db.sql("select id from app_user where id = ? for update").param(user).query(Long::class.java).list()
        // 팀마다 잠그고(id 순서로, 두 탈퇴가 겹쳐도 교착 없이) 잠근 뒤에 역할·인원을 다시 읽는다
        val teamIds = db.sql("select team_id from team_member where user_id = ? and status in ('APPROVED', 'PENDING') order by team_id").param(user)
            .query(Long::class.java).list().filterNotNull()
        teamIds.forEach { db.lockTeam(it) }
        db.sql("delete from push_subscription where user_id = ?").param(user).update() // 어느 기기로도 더 보내지 않는다
        for (teamId in teamIds) {
            val (memberId, role, status) = db.sql("select id, role, status from team_member where team_id = ? and user_id = ?").params(teamId, user)
                .query { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getString(3)) }.single()
            // 끝났거나 삭제 예약된 팀은 어차피 지워지니 막지 않는다
            val (name, closing) = db.sql("select name, ends_on < ? or deletion_scheduled_at is not null from team where id = ?").params(kr.teamlog.team.RetentionService.today(), teamId)
                .query { rs, _ -> rs.getString(1) to rs.getBoolean(2) }.single()
            if (status == "APPROVED" && role == "ORGANIZER" && !closing) {
                val others = db.sql("select count(*) from team_member where team_id = ? and status = 'APPROVED' and id <> ?").params(teamId, memberId).query(Long::class.java).single()
                val orgs = db.sql("select count(*) from team_member where team_id = ? and status = 'APPROVED' and role = 'ORGANIZER'").param(teamId).query(Long::class.java).single()
                if (others > 0 && orgs == 1L) throw IllegalStateException("'$name'의 정리 담당을 다른 팀원에게 넘기거나 팀 삭제를 예약한 뒤 탈퇴할 수 있어요")
            }
            db.sql("update team_member set status = 'LEFT', role = 'MEMBER', written_name = '탈퇴한 팀원', decided_at = now() where id = ?").param(memberId).update()
            db.sql("update todo set owner_id = null where owner_id = ? and not done").param(memberId).update()
            // 승인된 사람이 아무도 안 남으면 7일 뒤 삭제, 기다리던 요청은 닫는다
            val left = db.sql("select count(*) from team_member where team_id = ? and status = 'APPROVED'").param(teamId).query(Long::class.java).single()
            if (left == 0L) {
                db.sql("update team set deletion_scheduled_at = coalesce(deletion_scheduled_at, now() + interval '7 days') where id = ?").param(teamId).update()
                db.sql("update team_member set status = 'REJECTED', decided_at = now() where team_id = ? and status = 'PENDING'").param(teamId).update()
            }
        }
        // R70: 먼저 나갔거나 거절·내보내진 팀에 남은 내가 적은 이름도 지운다. 대화 속 이름과 계정 연결(슬랙·디스코드 ID)은
        // 남긴다(R80: 근거 인용에서 탈퇴자 글을 가리는 데 쓴다. ID는 이미 그 사람 글에도 있다)
        db.sql("update team_member set written_name = '탈퇴한 팀원' where user_id = ?").param(user).update()
        db.sql("update decision_report set note = '' where note <> '' and member_id in (select id from team_member where user_id = ?)").param(user).update() // R123: 신고 메모에 적힌 개인정보도
        val mail = db.sql("select email from app_user where id = ?").param(user).query(String::class.java).list().firstOrNull()
        if (mail != null) { db.sql("delete from login_code where email = ?").param(mail).update(); db.sql("delete from login_fail where email = ?").param(mail).update() }
        db.sql("delete from login_session where user_id = ?").param(user).update()
        db.sql("update app_user set email = null, kakao_id = null, display_name = '탈퇴한 팀원', marketing = false, agreed_at = null, terms_version = null, deleted_at = now() where id = ?").param(user).update()
    }

    fun setMarketing(user: Long, on: Boolean) { db.sql("update app_user set marketing = ? where id = ?").params(on, user).update() }

    fun logout(token: String) { db.sql("delete from login_session where token_hash = ?").param(sha(token)).update() }

    fun state(): String = ByteArray(16).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
}
