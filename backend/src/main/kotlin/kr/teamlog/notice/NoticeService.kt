package kr.teamlog.notice

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service

/** 알림 한 줄 남기기. 실패해도 본래 일을 막지 않도록 호출하는 트랜잭션 안에서 그냥 insert 한 번 */
fun JdbcClient.notice(teamId: Long, kind: String, memberId: Long? = null, decisionId: Long? = null, decisions: Int? = null, todos: Int? = null) {
    sql("insert into notice(team_id, kind, member_id, decision_id, decisions, todos) values (?, ?, ?, ?, ?, ?)")
        .params(listOf<Any?>(teamId, kind, memberId, decisionId, decisions, todos)).update()
}

data class Notice(
    val id: Long, val teamId: Long, val team: String, val kind: String,
    val who: String?, val memberId: Long?, val pending: Boolean,
    val decisionId: Long?, val topic: String?, val value: String?, val proposed: String?,
    val decisions: Int?, val todos: Int?, val at: String, val unread: Boolean,
)

@Service
class NoticeService(private val db: JdbcClient) {
    /**
     * 지금 승인된 팀의 최근 30일 알림(최대 50개). 팀에 들어온 뒤 생긴 것만, 내가 한 일은 빼고.
     * 참여 요청은 정리 담당에게만. 이름은 지금 승인된 팀원일 때만(요청은 적은 이름).
     */
    fun list(userId: Long): List<Notice> = db.sql(
        """select n.id, n.team_id, t.name, n.kind,
                  case when n.kind = 'JOIN_REQUEST' then w.written_name when w.status = 'APPROVED' then coalesce(w.chat_name, w.written_name) end,
                  n.member_id, w.status = 'PENDING', n.decision_id, d.topic, d.value, d.proposed, n.decisions, n.todos,
                  to_char(n.created_at at time zone 'Asia/Seoul', 'YYYY-MM-DD"T"HH24:MI'),
                  n.created_at > coalesce(u.notice_seen_at, '-infinity')
           from notice n
           join team t on t.id = n.team_id
           join team_member me on me.team_id = n.team_id and me.user_id = :u and me.status = 'APPROVED'
           join app_user u on u.id = :u
           left join team_member w on w.id = n.member_id
           left join decision d on d.id = n.decision_id
           where n.created_at > now() - interval '30 days'
             and n.created_at >= coalesce(me.decided_at, me.requested_at)
             and (n.kind <> 'JOIN_REQUEST' or me.role = 'ORGANIZER')
             and (n.member_id is null or n.member_id <> me.id)
           order by n.created_at desc, n.id desc limit 50""",
    ).param("u", userId).query { rs, _ ->
        Notice(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getObject(6) as Long?, rs.getBoolean(7),
            rs.getObject(8) as Long?, rs.getString(9), rs.getString(10), rs.getString(11), rs.getObject(12) as Int?, rs.getObject(13) as Int?,
            rs.getString(14), rs.getBoolean(15))
    }.list()

    fun unread(userId: Long): Int = list(userId).count { it.unread }

    fun seen(userId: Long) { db.sql("update app_user set notice_seen_at = now() where id = ?").param(userId).update() }
}
