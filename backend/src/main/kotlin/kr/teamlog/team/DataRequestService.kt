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

    fun submit(kind: String, name: String, contact: String, teamHint: String, chatName: String, detail: String): LocalDate {
        require(kind == "ACCESS" || kind == "DELETE") { "열람과 삭제 중에 골라 주세요" }
        require(name.isNotBlank() && name.length <= 50) { "이름을 50자까지 적어 주세요" }
        require(email.matches(contact.trim()) && contact.length <= 200) { "답을 받을 메일 주소를 적어 주세요" }
        require(teamHint.length <= 200 && chatName.length <= 50 && detail.length <= 2000) { "내용이 너무 길어요" }
        val today = db.sql("select count(*) from data_request where lower(contact) = lower(?) and created_at > now() - interval '1 day'")
            .param(contact.trim()).query(Long::class.java).single()
        check(today < 3) { "같은 메일로는 하루 3번까지 보낼 수 있어요. 내일 다시 보내 주세요" }
        val due = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(10)
        db.sql("insert into data_request(kind, name, contact, team_hint, chat_name, detail, due_on) values (?, ?, ?, ?, ?, ?, ?)")
            .params(kind, name.trim(), contact.trim(), teamHint.trim(), chatName.trim(), detail.trim(), due).update()
        return due
    }
}
