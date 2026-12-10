package kr.teamlog.team

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

class AccessDenied(msg: String) : RuntimeException(msg)

data class Member(val id: Long, val teamId: Long, val userId: Long, val role: String, val status: String, val writtenName: String, val chatName: String?)

/**
 * 승인제(기획안 5-1, 6-2):
 * - 링크로 들어온 사람은 PENDING. 정리 담당(ORGANIZER)이 승인해야 장부를 본다
 * - 승인 때 대화 속 이름을 연결한다. 한 이름에는 승인된 사람 한 명만
 * - 승인 전에는 멤버 목록·들어온 사람 수도 보여 주지 않는다 → 모든 읽기는 requireApproved를 거친다
 */
@Service
class MembershipService(private val db: JdbcClient) {

    private fun find(teamId: Long, userId: Long): Member? =
        db.sql("select id, team_id, user_id, role, status, written_name, chat_name from team_member where team_id = ? and user_id = ?")
            .params(teamId, userId)
            .query { rs, _ -> Member(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)) }
            .optional().orElse(null)

    @Transactional
    fun createTeam(name: String, creatorUserId: Long, creatorName: String): Long {
        val teamId = db.sql("insert into team(name) values (?) returning id").param(name).query(Long::class.java).single()
        db.sql("insert into team_member(team_id, user_id, role, status, written_name, chat_name, decided_at) values (?, ?, 'ORGANIZER', 'APPROVED', ?, ?, now())")
            .params(teamId, creatorUserId, creatorName, creatorName).update()
        return teamId
    }

    /** 팀원이 링크로 들어와 자기 이름을 적는다 */
    @Transactional
    fun requestJoin(teamId: Long, userId: Long, writtenName: String) {
        require(writtenName.isNotBlank()) { "이름을 적어 주세요" }
        val existing = find(teamId, userId)
        if (existing != null && existing.status in setOf("APPROVED", "PENDING")) return
        if (existing != null && existing.status in setOf("REJECTED", "REMOVED")) throw AccessDenied("들어갈 수 없는 팀이에요")
        if (existing == null && db.sql("select count(*) from team where id = ?").param(teamId).query(Long::class.java).single() == 0L) {
            throw AccessDenied("들어갈 수 없는 팀이에요") // 없는 팀도 같은 말로(팀 존재 여부를 드러내지 않음)
        }
        // 나갔다(LEFT) 다시 오는 사람만 되살린다. 역할·대화 속 이름은 초기화해서 다시 승인받게 한다
        db.sql(
            """insert into team_member(team_id, user_id, written_name) values (?, ?, ?)
               on conflict (team_id, user_id) do update set status = 'PENDING', role = 'MEMBER', chat_name = null,
                   written_name = excluded.written_name, requested_at = now(), decided_by = null, decided_at = null
               where team_member.status = 'LEFT'""",
        ).params(teamId, userId, writtenName.trim()).update()
    }

    fun requireApproved(teamId: Long, userId: Long): Member =
        find(teamId, userId)?.takeIf { it.status == "APPROVED" } ?: throw AccessDenied("승인된 팀원만 볼 수 있어요")

    fun requireOrganizer(teamId: Long, userId: Long): Member =
        requireApproved(teamId, userId).takeIf { it.role == "ORGANIZER" } ?: throw AccessDenied("정리 담당만 할 수 있어요")

    @Transactional
    fun approve(teamId: Long, organizerUserId: Long, memberId: Long, chatName: String) {
        val by = requireOrganizer(teamId, organizerUserId)
        val name = chatName.trim()
        require(name.isNotEmpty()) { "대화 속 이름을 골라 주세요" }
        val n = db.sql("update team_member set status = 'APPROVED', chat_name = ?, decided_by = ?, decided_at = now() where id = ? and team_id = ? and status = 'PENDING'")
            .params(name, by.id, memberId, teamId).update()
        check(n == 1) { "승인할 요청이 없어요" }
    }

    @Transactional
    fun reject(teamId: Long, organizerUserId: Long, memberId: Long) {
        val by = requireOrganizer(teamId, organizerUserId)
        val n = db.sql("update team_member set status = 'REJECTED', decided_by = ?, decided_at = now() where id = ? and team_id = ? and status = 'PENDING'")
            .params(by.id, memberId, teamId).update()
        check(n == 1) { "거절할 요청이 없어요" }
    }

    /** 승인 대기 목록은 정리 담당만 */
    fun pending(teamId: Long, organizerUserId: Long): List<Member> {
        requireOrganizer(teamId, organizerUserId)
        return db.sql("select id, team_id, user_id, role, status, written_name, chat_name from team_member where team_id = ? and status = 'PENDING' order by requested_at")
            .param(teamId)
            .query { rs, _ -> Member(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)) }
            .list()
    }
}
