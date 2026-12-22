package kr.teamlog.board

import kr.teamlog.team.requireOpen
import kr.teamlog.ledger.lockTeam
import kr.teamlog.notice.notice
import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/** ownerLeft: 담당자가 나갔거나 내보내짐(이름·id는 가리고 화면에 "나간 팀원") */
data class BoardItem(val id: Long, val task: String, val ownerId: Long?, val ownerName: String?, val due: LocalDate?, val done: Boolean, val recheck: Boolean, val ownerLeft: Boolean = false, val decisionId: Long? = null)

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
            """select t.id, t.task, case when m.status = 'APPROVED' then t.owner_id end, case when m.status = 'APPROVED' then m.chat_name end, t.due, t.done, t.recheck,
                      m.id is not null and m.status <> 'APPROVED', t.decision_id
               from todo t left join team_member m on m.id = t.owner_id
               where t.team_id = :team and (:mine = false or t.owner_id = :me)
               order by t.done, t.owner_id nulls last, t.due nulls last, t.id""",
        ).param("team", teamId).param("mine", mineOnly).param("me", me.id)
            .query { rs, _ ->
                BoardItem(rs.getLong(1), rs.getString(2), rs.getObject(3) as Long?, rs.getString(4), rs.getObject(5, LocalDate::class.java), rs.getBoolean(6), rs.getBoolean(7), rs.getBoolean(8), rs.getObject(9) as Long?)
            }.list()
    }

    @Transactional
    fun setDone(teamId: Long, userId: Long, todoId: Long, done: Boolean) {
        db.lockTeam(teamId) // 나가기와 겹칠 때 나간 사람이 체크하지 못하게
        val me = members.requireApproved(teamId, userId)
        db.requireOpen(teamId) // 잠금·권한 다음(팀원이 아니면 끝났는지도 모르게)
        val n = db.sql("update todo set done = ?, recheck = false where id = ? and team_id = ? and owner_id = ?").params(done, todoId, teamId, me.id).update()
        if (n != 1) throw AccessDenied("내가 맡은 일만 체크할 수 있어요")
    }

    /**
     * 할 일 직접 추가(B12 '빠진 내 일 추가', B17 정리 담당). 팀원은 자기 일만, 정리 담당은 누구에게나(memberId null = 담당자 없음).
     * 같은 이름의 할 일이 이미 있으면 정리가 다시 만들지 않는다(같은 이름으로 합쳐짐)
     */
    @Transactional
    fun add(teamId: Long, userId: Long, task: String, due: LocalDate?, memberId: Long?): Long {
        db.lockTeam(teamId)
        val me = members.requireApproved(teamId, userId)
        db.requireOpen(teamId) // 잠금·권한 다음(팀원이 아니면 끝났는지도 모르게)
        val t = kr.teamlog.ledger.sameTask(task)
        require(kr.teamlog.ledger.cleanText(t)) { "할 일은 1~200자로 적어 주세요" }
        val today = kr.teamlog.team.RetentionService.today()
        require(due == null || due in today.minusYears(1)..today.plusYears(5)) { "마감일은 1년 전부터 5년 뒤 사이로 정해 주세요" }
        if (me.role != "ORGANIZER") require(memberId == me.id) { "팀원은 자기 할 일만 더할 수 있어요" }
        if (memberId != null) {
            val ok = db.sql("select count(*) from team_member where id = ? and team_id = ? and status = 'APPROVED'").params(memberId, teamId).query(Long::class.java).single() == 1L
            require(ok) { "팀원을 찾지 못했어요" }
        }
        // 정리(AI)도 이름이 같으면 새로 만들지 않으니, 끝낸 일·남의 일과 겹쳐도 거절한다
        val dup = db.sql("select task from todo where team_id = ?").param(teamId).query(String::class.java).list().any { it != null && kr.teamlog.ledger.sameTask(it) == t }
        check(!dup) { "같은 이름의 할 일이 팀에 이미 있어요. 팀 전체에서 찾아보세요" }
        return db.sql("insert into todo(team_id, task, owner_id, due) values (?, ?, ?, ?) returning id")
            .params(listOf<Any?>(teamId, t, memberId, due)).query(Long::class.java).single()
    }

    /** 마감 바꾸기(W4): 정리 담당은 어떤 일이든, 팀원은 자기 일만. null이면 날짜 없음 */
    @Transactional
    fun setDue(teamId: Long, userId: Long, todoId: Long, due: LocalDate?) {
        db.lockTeam(teamId)
        val me = members.requireApproved(teamId, userId)
        db.requireOpen(teamId) // 잠금·권한 다음(팀원이 아니면 끝났는지도 모르게)
        val today = kr.teamlog.team.RetentionService.today()
        require(due == null || due in today.minusYears(1)..today.plusYears(5)) { "마감일은 1년 전부터 5년 뒤 사이로 정해 주세요" }
        val n = db.sql("update todo set due = ? where id = ? and team_id = ? and (? or owner_id = ?)")
            .params(listOf<Any?>(due, todoId, teamId, me.role == "ORGANIZER", me.id)).update()
        if (n != 1) throw AccessDenied("내가 맡은 일만 마감을 바꿀 수 있어요")
    }

    @Transactional
    fun claim(teamId: Long, userId: Long, todoId: Long) {
        db.lockTeam(teamId) // 나가기와 겹칠 때 나간 사람이 담당으로 남지 않게
        val me = members.requireApproved(teamId, userId)
        db.requireOpen(teamId) // 잠금·권한 다음(팀원이 아니면 끝났는지도 모르게)
        val n = db.sql("update todo set owner_id = ? where id = ? and team_id = ? and owner_id is null").params(me.id, todoId, teamId).update()
        check(n == 1) { "이미 담당자가 있어요" }
    }

    /** 기획안 '내 일이 아니에요': 내가 맡은 안 끝난 일을 담당자 없음으로 돌린다(모두에게 보인다) */
    @Transactional
    fun release(teamId: Long, userId: Long, todoId: Long) {
        db.lockTeam(teamId)
        val me = members.requireApproved(teamId, userId)
        db.requireOpen(teamId)
        val n = db.sql("update todo set owner_id = null where id = ? and team_id = ? and owner_id = ? and not done").params(todoId, teamId, me.id).update()
        check(n == 1) { "내가 맡은 안 끝난 할 일만 돌려놓을 수 있어요" }
    }

    /**
     * 정리 담당이 할 일 담당자를 정한다(C4 "이 일은 누가 맡았나요?"). memberId가 null이면 비운다.
     * 담당자가 바뀌면 완료 체크를 푼다(다른 사람이 끝낸 것으로 보이지 않게)
     */
    @Transactional
    fun assign(teamId: Long, organizerUserId: Long, todoId: Long, memberId: Long?) {
        db.lockTeam(teamId)
        val org = members.requireOrganizer(teamId, organizerUserId)
        db.requireOpen(teamId) // 잠금·권한 다음(팀원이 아니면 끝났는지도 모르게)
        if (memberId != null) {
            val ok = db.sql("select count(*) from team_member where id = ? and team_id = ? and status = 'APPROVED'").params(memberId, teamId).query(Long::class.java).single() == 1L
            require(ok) { "팀원을 찾지 못했어요" }
        }
        val prev = db.sql("select owner_id from todo where id = ? and team_id = ?").params(todoId, teamId).query { rs, _ -> rs.getObject(1) as Long? }.list().firstOrNull()
        val n = db.sql("update todo set done = done and owner_id is not distinct from ?, owner_id = ? where id = ? and team_id = ?")
            .params(listOf<Any?>(memberId, memberId, todoId, teamId)).update()
        require(n == 1) { "할 일을 찾지 못했어요" }
        // 이미 '다시 확인'인 할 일을 새로 맡으면 그 사람은 아직 알림을 못 받았다
        // 같은 사람을 다시 지정하면 알림을 또 만들지 않는다
        if (memberId != null && memberId != org.id && memberId != prev) {
            db.sql("select decision_id, task from todo where id = ? and recheck and not done").param(todoId)
                .query { rs, _ -> (rs.getObject(1) as Long?) to rs.getString(2) }.list()
                .forEach { (d, task) -> db.notice(teamId, "RECHECK", actorId = org.id, memberId = memberId, decisionId = d, value = task) }
        }
    }
}
