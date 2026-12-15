package kr.teamlog.ledger

import org.springframework.core.task.TaskExecutor
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service

/**
 * B2 정리를 백그라운드로: 화면을 떠나도 계속 돌고, 화면은 진행을 물어본다.
 * 팀마다 하나만 돈다(부분 유일 인덱스). 10분이 넘도록 안 끝난 작업(서버 재시작 등)은 실패로 본다(B3b).
 */
@Service
class SummarizeJobs(private val db: JdbcClient, private val ledger: LedgerService, private val members: kr.teamlog.team.MembershipService, @param:org.springframework.beans.factory.annotation.Qualifier("applicationTaskExecutor") private val executor: TaskExecutor) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    fun start(teamId: Long, userId: Long): Map<String, Any?> {
        ledger.requireSummarizable(teamId, userId)
        db.sql("update summarize_job set status = 'FAILED', finished_at = now() where team_id = ? and status = 'RUNNING' and started_at < now() - interval '10 minutes'")
            .param(teamId).update()
        val id = db.sql("insert into summarize_job(team_id) values (?) on conflict (team_id) where status = 'RUNNING' do nothing returning id")
            .param(teamId).query(Long::class.java).optional().orElse(null)
            ?: return latest(teamId, userId)!! // 이미 돌고 있으면 그 작업을 보여 준다
        executor.execute { run(id, teamId, userId) }
        return latest(teamId, userId)!!
    }

    private fun run(id: Long, teamId: Long, userId: Long) {
        val status = try {
            val r = ledger.summarize(teamId, userId) { p ->
                db.sql("update summarize_job set step = ?, total = ?, done = ?, authors = ?, first_at = ?::timestamp, last_at = ?::timestamp where id = ?")
                    .params(listOf<Any?>(p.step, p.total, p.done, p.authors, p.firstAt, p.lastAt, id)).update()
            }
            if (r.failed > 0) "FAILED" else "DONE"
        } catch (e: Exception) {
            log.warn("정리 작업 실패 team={}: {}", teamId, e.javaClass.simpleName); "FAILED"
        }
        db.sql("update summarize_job set status = ?, finished_at = now() where id = ?").params(status, id).update()
    }

    /** 이 팀의 마지막 정리 작업(없으면 null) */
    fun latest(teamId: Long, userId: Long): Map<String, Any?>? {
        members.requireApproved(teamId, userId)
        return db.sql(
            """select id, case when status = 'RUNNING' and started_at < now() - interval '10 minutes' then 'FAILED' else status end,
                      step, total, done, authors, first_at, last_at, started_at
               from summarize_job where team_id = ? order by id desc limit 1""",
        ).param(teamId).query { rs, _ ->
            mapOf(
                "id" to rs.getLong(1), "status" to rs.getString(2), "step" to rs.getInt(3), "total" to rs.getInt(4), "done" to rs.getInt(5),
                "authors" to rs.getInt(6), "firstAt" to rs.getTimestamp(7)?.toLocalDateTime()?.toString()?.take(16),
                "lastAt" to rs.getTimestamp(8)?.toLocalDateTime()?.toString()?.take(16), "startedAt" to rs.getTimestamp(9).toInstant().toString(),
            )
        }.list().firstOrNull()
    }
}
