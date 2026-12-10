package kr.teamlog.board

import kr.teamlog.ledger.lockTeam
import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

data class BoardItem(val id: Long, val task: String, val ownerId: Long?, val ownerName: String?, val due: LocalDate?, val done: Boolean, val recheck: Boolean)

/**
 * 약속 보드(기획안 3-6, 화면 B17):
 * - 승인된 팀원 누구나 팀 전체를 본다. "내 할 일"은 내 것만
 * - 완료 체크는 담당자 본인만(남의 일을 대신 끝내지 못하게)
 * - 담당자 없는 일은 누구나 "내가 할게요"로 맡는다(먼저 맡은 사람만)
 */
@Service
class BoardService(private val db: JdbcClient, private val members: MembershipService) {

    fun board(teamId: Long, userId: Long, mineOnly: Boolean = false): List<BoardItem> {
        val me = members.requireApproved(teamId, userId)
        return db.sql(
            """select t.id, t.task, t.owner_id, case when m.status = 'APPROVED' then m.chat_name else '나간 팀원' end, t.due, t.done, t.recheck
               from todo t left join team_member m on m.id = t.owner_id
               where t.team_id = :team and (:mine = false or t.owner_id = :me)
               order by t.done, t.owner_id nulls last, t.due nulls last, t.id""",
        ).param("team", teamId).param("mine", mineOnly).param("me", me.id)
            .query { rs, _ ->
                BoardItem(rs.getLong(1), rs.getString(2), rs.getObject(3) as Long?, rs.getString(4), rs.getObject(5, LocalDate::class.java), rs.getBoolean(6), rs.getBoolean(7))
            }.list()
    }

    @Transactional
    fun setDone(teamId: Long, userId: Long, todoId: Long, done: Boolean) {
        val me = members.requireApproved(teamId, userId)
        val n = db.sql("update todo set done = ?, recheck = false where id = ? and team_id = ? and owner_id = ?").params(done, todoId, teamId, me.id).update()
        if (n != 1) throw AccessDenied("내가 맡은 일만 체크할 수 있어요")
    }

    @Transactional
    fun claim(teamId: Long, userId: Long, todoId: Long) {
        val me = members.requireApproved(teamId, userId)
        val n = db.sql("update todo set owner_id = ? where id = ? and team_id = ? and owner_id is null").params(me.id, todoId, teamId).update()
        check(n == 1) { "이미 담당자가 있어요" }
    }

    /**
     * 정리 담당이 할 일 담당자를 정한다(C4 "이 일은 누가 맡았나요?"). memberId가 null이면 비운다.
     * 담당자가 바뀌면 완료 체크를 푼다(다른 사람이 끝낸 것으로 보이지 않게)
     */
    @Transactional
    fun assign(teamId: Long, organizerUserId: Long, todoId: Long, memberId: Long?) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, organizerUserId)
        if (memberId != null) {
            val ok = db.sql("select count(*) from team_member where id = ? and team_id = ? and status = 'APPROVED'").params(memberId, teamId).query(Long::class.java).single() == 1L
            require(ok) { "팀원을 찾지 못했어요" }
        }
        val n = db.sql("update todo set done = done and owner_id is not distinct from ?, owner_id = ? where id = ? and team_id = ?")
            .params(listOf<Any?>(memberId, memberId, todoId, teamId)).update()
        require(n == 1) { "할 일을 찾지 못했어요" }
    }
}
