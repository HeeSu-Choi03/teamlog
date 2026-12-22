package kr.teamlog.notice

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service

/** 알림 한 줄 남기기(부르는 쪽 트랜잭션 안에서) */
fun JdbcClient.notice(
    teamId: Long, kind: String, memberId: Long? = null, actorId: Long? = null, decisionId: Long? = null,
    value: String? = null, decisions: Int? = null, todos: Int? = null,
) {
    sql("insert into notice(team_id, kind, member_id, actor_id, decision_id, value, decisions, todos) values (?, ?, ?, ?, ?, ?, ?, ?)")
        .params(listOf<Any?>(teamId, kind, memberId, actorId, decisionId, value, decisions, todos)).update()
}

/** 결정이 바뀌면 걸린 할 일을 '다시 확인'으로, 새로 그렇게 된 할 일은 담당에게 알림(바꾼 사람이 담당이면 빼고) */
fun JdbcClient.recheckTodos(teamId: Long, decisionId: Long, actorId: Long?) {
    sql("update todo set recheck = true where decision_id = ? and not done and not recheck returning owner_id, task")
        .param(decisionId).query { rs, _ -> (rs.getObject(1) as Long?) to rs.getString(2) }.list()
        .forEach { (owner, task) -> if (owner != null && owner != actorId) notice(teamId, "RECHECK", actorId = actorId, memberId = owner, decisionId = decisionId, value = task) }
}

/** 담당 한 사람에게만 가는 알림 */
const val TO_OWNER = "('RECHECK', 'DUE_SOON', 'PURGE_SOON')"

data class Notice(
    val id: Long, val teamId: Long, val team: String, val kind: String,
    val who: String?, val memberId: Long?, val pending: Boolean,
    val decisionId: Long?, val topic: String?, val value: String?,
    val decisions: Int?, val todos: Int?, val at: String, val unread: Boolean,
)

@Service
class NoticeService(private val db: JdbcClient) {
    /**
     * 받는 사람: 지금 승인된 팀원(삭제 예약 팀 제외), 팀에 들어온 뒤의 일만, 내가 했거나 나에 대한 일은 빼고, 참여 요청은 승인할 수 있는 사람(정리 담당, 누구나 모드면 팀원)만.
     * 이름은 지금 승인됐거나 기다리는 사람만. 최근 30일.
     */
    private val from = """
           from notice n
           join team t on t.id = n.team_id and (t.deletion_scheduled_at is null or n.kind = 'DELETION')
           join team_member me on me.team_id = n.team_id and me.user_id = :u and me.status = 'APPROVED'
           join app_user u on u.id = :u
           left join team_member w on w.id = n.member_id
           left join decision d on d.id = n.decision_id
           where n.created_at > now() - interval '30 days'
             and n.created_at >= coalesce(me.decided_at, me.requested_at)
             and (n.kind <> 'JOIN_REQUEST' or me.role = 'ORGANIZER' or (select anyone_approves from team where id = me.team_id))
             -- R86: 마감 알림은 아직 그 사람이 맡은 안 끝난 일일 때만
             and (n.kind <> 'DUE_SOON' or exists (select 1 from todo td where td.id = n.todo_id and td.owner_id = n.member_id and not td.done and td.due = n.on_date and n.on_date >= (now() at time zone 'Asia/Seoul')::date))
             and (case when n.kind in $TO_OWNER then n.member_id = me.id
                       when n.kind = 'SUMMARIZED' then n.actor_id = me.id -- R86: 정리 끝은 올린 사람에게만(푸시·설정 문구와 같게)
                       else n.actor_id is distinct from me.id and n.member_id is distinct from me.id end)"""

    fun list(userId: Long): List<Notice> = db.sql(
        """select n.id, n.team_id, t.name, n.kind,
                  case when w.status in ('APPROVED', 'PENDING') then coalesce(w.chat_name, w.written_name) end,
                  n.member_id, w.status = 'PENDING', case when d.status = 'DISMISSED' then null else n.decision_id end, -- R132: 뺀 결정으로 가는 링크 없이
                  case when d.status = 'DISMISSED' then null else d.topic end, case when d.status = 'DISMISSED' and n.kind in ('PROPOSED', 'CONFIRMED', 'UNCONFIRMED') then null else n.value end, n.decisions, n.todos,
                  to_char(n.created_at at time zone 'Asia/Seoul', 'YYYY-MM-DD"T"HH24:MI'), n.id > u.notice_seen_id
           $from
           order by n.id desc limit 50""",
    ).param("u", userId).query { rs, _ ->
        Notice(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getObject(6) as Long?, rs.getBoolean(7),
            rs.getObject(8) as Long?, rs.getString(9), rs.getString(10), rs.getObject(11) as Int?, rs.getObject(12) as Int?,
            rs.getString(13), rs.getBoolean(14))
    }.list()

    fun unread(userId: Long): Int = db.sql("select count(*) $from and n.id > u.notice_seen_id").param("u", userId).query(Int::class.java).single()

    /** 화면에 보여 준 가장 새 알림까지 읽음(그 뒤에 생긴 것은 그대로 새 알림) */
    fun seen(userId: Long, upTo: Long) {
        db.sql("update app_user set notice_seen_id = greatest(notice_seen_id, least(?, (select coalesce(max(id), 0) from notice))) where id = ?").params(upTo, userId).update()
    }

    /** 9시가 지나면 10분마다 확인한다(9시에 서버가 꺼져 있었어도 그날 보내게) */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 600_000, initialDelay = 60_000)
    fun dueSoonTick() { if (java.time.LocalTime.now(java.time.ZoneId.of("Asia/Seoul")).hour >= 9) { dueSoon(); purgeSoon() } }

    /** R162: 팀 기록이 지워지는 날 30일 전부터 그날 전까지, 승인된 팀원 모두에게 한 번(서버가 꺼져 있던 날이 있어도) */
    fun purgeSoon(today: java.time.LocalDate = kr.teamlog.team.RetentionService.today()) {
        db.sql(
            """insert into notice(team_id, kind, member_id, value, on_date)
               select t.id, 'PURGE_SOON', m.id, p.day::text, p.day from team t
               cross join lateral (select (t.ends_on + make_interval(years => ?))::date as day) p
               join team_member m on m.team_id = t.id and m.status = 'APPROVED'
               where t.deletion_scheduled_at is null and p.day - 30 <= ? and ? < p.day
               on conflict (team_id, member_id, on_date) where kind = 'PURGE_SOON' do nothing""",
        ).params(kr.teamlog.team.RetentionService.TEAM_YEARS.toInt(), today, today).update()
    }

    /** 마감 하루 전: 내일 마감인 안 끝난 할 일을 담당에게(진행 중인 팀만), 할 일·마감일마다 한 번 */
    fun dueSoon(today: java.time.LocalDate = kr.teamlog.team.RetentionService.today()) {
        val tomorrow = today.plusDays(1)
        db.sql(
            """insert into notice(team_id, kind, member_id, value, todo_id, on_date)
               select td.team_id, 'DUE_SOON', td.owner_id, td.task, td.id, td.due from todo td
               join team t on t.id = td.team_id and t.deletion_scheduled_at is null and t.ends_on >= ?
               join team_member m on m.id = td.owner_id and m.status = 'APPROVED'
               where td.due = ? and not td.done
               on conflict (todo_id, on_date) where kind = 'DUE_SOON' do nothing""",
        ).params(today, tomorrow).update()
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 30 4 * * *", zone = "Asia/Seoul")
    fun purge() { db.sql("delete from notice where created_at < now() - interval '30 days'").update() }
}
