package kr.teamlog.team

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.ZoneId

/**
 * 가입 없이 쓰는 열람·삭제 요청(P7). 받기만 하고 처리는 운영자가 docs/data-requests.md의 쿼리로 한다(관리자 화면 없음).
 * ponytail: 같은 연락처 하루 3건 제한뿐. 봇이 연락처를 바꿔 가며 보내면 앞단(프록시)에서 IP 제한
 */
@Service
class DataRequestService(private val db: JdbcClient) {
    private val email = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    /** 같은 메일로 보는 기준: 대소문자, 앞뒤 공백, +태그(a+x@b = a@b)를 무시 */
    private fun mailKey(s: String) = s.trim().lowercase().replace(Regex("\\+[^@]*@"), "@")
    // 줄바꿈·탭 말고 제어문자·방향 바꾸는 글자는 받지 않는다(NUL은 DB가 거부해 500, 나머지는 운영자 화면을 속일 수 있음)
    private val hidden = Regex("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]")

    @org.springframework.transaction.annotation.Transactional
    fun submit(kind: String, name: String, contact: String, teamHint: String, chatName: String, detail: String, ip: String = ""): LocalDate {
        require(kind == "ACCESS" || kind == "DELETE") { "열람과 삭제 중에 골라 주세요" }
        require(name.isNotBlank() && name.length <= 50) { "이름을 50자까지 적어 주세요" }
        require(email.matches(contact.trim()) && contact.length <= 200) { "답을 받을 메일 주소를 적어 주세요" }
        require(teamHint.length <= 200 && chatName.length <= 50 && detail.length <= 2000) { "내용이 너무 길어요" }
        require(listOf(name, contact, teamHint, chatName).none { it.contains('\n') } && listOf(name, contact, teamHint, chatName, detail).none { hidden.containsMatchIn(it) }) { "쓸 수 없는 글자가 들어 있어요" }
        val key = mailKey(contact)
        // 요청 전체를 한 잠금으로: 연락처별 3건과 전체 300건 상한이 동시에 보내도 넘지 않게(요청이 드물어 한 줄로 세워도 된다)
        db.sql("select pg_advisory_xact_lock(1, hashtext('data_request'))").query { _, _ -> 1 }.list()
        val today = db.sql("select count(*) from data_request where lower(regexp_replace(trim(contact), '\\+[^@]*@', '@')) = ? and created_at > now() - interval '1 day'")
            .param(key).query(Long::class.java).single()
        check(today < 3) { "요청이 너무 많아요. 내일 다시 보내 주세요" }
        // R113: 연락처를 바꿔 가며 한 곳에서 전체 상한을 채우지 못하게 IP별 하루 10건
        if (ip.isNotBlank()) check(db.sql("select count(*) from data_request where ip = ? and created_at > now() - interval '1 day'").param(ip).query(Long::class.java).single() < 10) { "요청이 너무 많아요. 내일 다시 보내 주세요" }
        // 연락처를 바꿔 가며 도배하지 못하게 전체 하루 상한(S-15)
        val all = db.sql("select count(*) from data_request where created_at > now() - interval '1 day'").query(Long::class.java).single()
        check(all < 300) { "지금은 요청을 받을 수 없어요. 내일 다시 보내 주세요" }
        val due = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(10)
        db.sql("insert into data_request(kind, name, contact, team_hint, chat_name, detail, due_on, ip) values (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(kind, name.trim(), contact.trim(), teamHint.trim(), chatName.trim(), detail.trim(), due, ip).update()
        return due
    }
}
