package kr.teamlog.ledger

import kr.teamlog.team.MembershipService
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

data class Report(val id: Long, val decisionId: Long, val topic: String, val kind: String, val note: String, val reporter: String?, val createdAt: OffsetDateTime)

/** 결정 상세의 "문제 신고" 1탭. 처리는 정리 담당이 장부에서 고치거나 빼기로 하고, 여기서는 받고 닫기만 */
@Service
class ReportService(private val db: JdbcClient, private val members: MembershipService) {
    @org.springframework.transaction.annotation.Transactional
    fun report(teamId: Long, userId: Long, decisionId: Long, kind: String, note: String) {
        require(kind == "WRONG" || kind == "PRIVACY") { "신고 종류를 골라 주세요" }
        require(note.length <= 500) { "메모는 500자까지 적어 주세요" }
        // R74: 30건 한도를 동시에 넘지 않게 잠근다. 끝난 팀도 신고는 받는다(개인정보 신고가 막히지 않게)
        db.lockTeam(teamId)
        val me = members.requireApproved(teamId, userId)
        val found = db.sql("select count(*) from decision where id = ? and team_id = ? and status <> 'DISMISSED'").params(decisionId, teamId).query(Long::class.java).single()
        require(found == 1L) { "결정을 찾지 못했어요" }
        val open = db.sql("select count(*) from decision_report where team_id = ? and member_id = ? and resolved_at is null").params(teamId, me.id).query(Long::class.java).single()
        check(open < 30) { "처리 안 된 신고가 많아요. 정리 담당이 확인한 뒤 다시 보내 주세요" }
        db.sql("""insert into decision_report(team_id, decision_id, member_id, kind, note) values (?, ?, ?, ?, ?)
                  on conflict (decision_id, member_id, kind) where resolved_at is null do update set note = case when excluded.note = '' then decision_report.note else excluded.note end""")
            .params(teamId, decisionId, me.id, kind, note.trim()).update()
    }

    fun open(teamId: Long, organizer: Long): List<Report> {
        members.requireOrganizer(teamId, organizer)
        return db.sql("""select r.id, r.decision_id, d.topic, r.kind, r.note, m.chat_name, r.created_at from decision_report r
                         join decision d on d.id = r.decision_id left join team_member m on m.id = r.member_id
                         where r.team_id = ? and r.resolved_at is null order by (r.kind = 'PRIVACY') desc, r.created_at""").param(teamId)
            .query { rs, _ -> Report(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime::class.java)) }.list()
    }

    fun resolve(teamId: Long, organizer: Long, reportId: Long) {
        members.requireOrganizer(teamId, organizer)
        val n = db.sql("update decision_report set resolved_at = now() where id = ? and team_id = ? and resolved_at is null").params(reportId, teamId).update()
        require(n == 1) { "이미 처리했거나 없는 신고예요" }
    }
}
