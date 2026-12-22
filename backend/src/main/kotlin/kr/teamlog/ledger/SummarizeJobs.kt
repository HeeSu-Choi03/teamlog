package kr.teamlog.ledger

import org.springframework.core.task.TaskExecutor
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service

/**
 * B2 정리를 백그라운드로: 화면을 떠나도 계속 돌고, 화면은 진행을 물어본다.
 * 팀마다 하나만 돈다(부분 유일 인덱스). 진행이 10분 넘게 멈춘 작업은 실패로 본다(B3b).
 * 실패로 바뀐 작업은 다음 진행에서 스스로 멈추고, 끝나도 상태를 덮어쓰지 않는다.
 */
@Service
class SummarizeJobs(private val db: JdbcClient, private val ledger: LedgerService, private val members: kr.teamlog.team.MembershipService, @param:org.springframework.beans.factory.annotation.Qualifier("applicationTaskExecutor") private val executor: TaskExecutor) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    fun start(teamId: Long, userId: Long): Map<String, Any?> {
        ledger.requireSummarizable(teamId, userId)
        db.sql("update summarize_job set status = 'FAILED', finished_at = now() where team_id = ? and status = 'RUNNING' and beat < now() - interval '10 minutes'")
            .param(teamId).update()
        // 이미 돌고 있으면 한도와 상관없이 그 작업을 보여 준다
        if (db.sql("select count(*) from summarize_job where team_id = ? and status = 'RUNNING'").param(teamId).query(Long::class.java).single() > 0) return latest(teamId, userId)!!
        // R80·R82: 실패한 정리는 세지 않는다. AI 비용 상한(팀마다 하루 30번). ponytail: 동시에 누르면 한두 번 넘을 수 있음, 엄격히 하려면 팀 잠금 안에서
        check(db.sql("select count(*) from summarize_job where team_id = ? and started_at > now() - interval '1 day' and status = 'FAILED'").param(teamId).query(Long::class.java).single() < 10) { "오늘 정리가 여러 번 실패했어요. 내일 다시 해 주세요" } // R125: 실패만 계속되면 AI 비용이 끝없이 들지 않게
        check(db.sql("select count(*) from summarize_job where team_id = ? and started_at > now() - interval '1 day' and status <> 'FAILED' and not (status = 'DONE' and total = 0)").param(teamId).query(Long::class.java).single() < 30) { "정리는 팀마다 하루 30번까지예요. 내일 다시 해 주세요" }
        val id = db.sql("insert into summarize_job(team_id, todo_from) values (?, (select coalesce(max(id), 0) from todo where team_id = ?)) on conflict (team_id) where status = 'RUNNING' do nothing returning id")
            .params(teamId, teamId).query(Long::class.java).optional().orElse(null)
            ?: return latest(teamId, userId)!! // 이미 돌고 있으면 그 작업을 보여 준다
        try {
            executor.execute { run(id, teamId, userId) }
        } catch (e: org.springframework.core.task.TaskRejectedException) {
            finish(id, "FAILED")
            throw IllegalStateException("지금은 정리를 시작할 수 없어요. 잠시 뒤 다시 해 주세요")
        }
        return latest(teamId, userId)!!
    }

    /** 서버가 다시 켜지면 돌던 작업은 없다: 바로 실패로(10분 기다리지 않게). ponytail: 서버가 여러 대면 서버별 표시가 필요 */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent::class)
    fun failLeftovers() {
        db.sql("update summarize_job set status = 'FAILED', finished_at = now() where status = 'RUNNING'").update()
    }

    private class Stopped : RuntimeException()

    private fun finish(id: Long, status: String) =
        db.sql("update summarize_job set status = ?, finished_at = now() where id = ? and status = 'RUNNING'").params(status, id).update()

    private fun run(id: Long, teamId: Long, userId: Long) {
        val status = try {
            val r = ledger.summarize(teamId, userId) { p ->
                val n = db.sql("update summarize_job set step = ?, total = ?, done = ?, authors = ?, first_at = ?::timestamp, last_at = ?::timestamp, beat = now() where id = ? and status = 'RUNNING'")
                    .params(listOf<Any?>(p.step, p.total, p.done, p.authors, p.firstAt, p.lastAt, id)).update()
                if (n == 0) throw Stopped() // 실패로 바뀌었으면 더 보내지 않는다
            }
            if (r.failed > 0) "FAILED" else "DONE"
        } catch (e: Throwable) {
            if (e !is Stopped) log.warn("정리 작업 실패 team={}: {}", teamId, e.javaClass.simpleName)
            "FAILED"
        }
        finish(id, status)
    }

    /** 이 팀의 마지막 정리 작업(없으면 null) */
    fun latest(teamId: Long, userId: Long): Map<String, Any?>? {
        members.requireApproved(teamId, userId)
        // 10분 넘게 멈춘 작업은 실제로 실패로 바꾼다(그래야 돌던 쪽도 다음 진행에서 멈춘다)
        db.sql("update summarize_job set status = 'FAILED', finished_at = now() where team_id = ? and status = 'RUNNING' and beat < now() - interval '10 minutes'")
            .param(teamId).update()
        return db.sql(
            """select id, status,
                      step, total, done, authors, first_at, last_at, started_at, todo_from,
                      exists(select 1 from summarize_job p where p.team_id = j.team_id and p.id < j.id and p.status = 'DONE' and p.total > 0)
               from summarize_job j where j.team_id = ? order by id desc limit 1""",
        ).param(teamId).query { rs, _ ->
            mapOf(
                "id" to rs.getLong(1), "status" to rs.getString(2), "step" to rs.getInt(3), "total" to rs.getInt(4), "done" to rs.getInt(5),
                "authors" to rs.getInt(6), "firstAt" to rs.getTimestamp(7)?.toLocalDateTime()?.toString()?.take(16),
                "lastAt" to rs.getTimestamp(8)?.toLocalDateTime()?.toString()?.take(16), "startedAt" to rs.getTimestamp(9).toInstant().toString(),
                "todoFrom" to rs.getLong(10), "first" to !rs.getBoolean(11),
            )
        }.list().firstOrNull()
    }
}
