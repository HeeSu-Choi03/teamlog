package kr.teamlog.team

import kr.teamlog.ledger.lockTeam
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.ZoneId

/**
 * 보관 기간(기획안 6-2, R12 309줄):
 * - 팀 끝나는 날 다음 날부터 RAW_DAYS일 뒤: 원문 본문·인용(근거는 메시지 본문을 보여 줌)·다른 이름을 지운다. 결정·할 일 내용은 남긴다
 * - 끝나는 날부터 TEAM_YEARS년 뒤: 팀째 지운다
 * ponytail: 기준일 문구(다음 날 vs 당일)는 사용자 결정 대기. 바뀌면 rawPurgeDay만 고치면 된다
 */
@Service
class RetentionService(private val db: JdbcClient, private val members: MembershipService) {
    companion object {
        const val RAW_DAYS = 30L
        const val TEAM_YEARS = 1L
        val ZONE: ZoneId = ZoneId.of("Asia/Seoul")
        fun rawPurgeDay(endsOn: LocalDate): LocalDate = endsOn.plusDays(1 + RAW_DAYS)
        fun teamPurgeDay(endsOn: LocalDate): LocalDate = endsOn.plusYears(TEAM_YEARS)
        fun today(): LocalDate = LocalDate.now(ZONE)
    }

    /** 정리 담당이 끝나는 날을 정한다. 이미 원문이 지워진 날짜로는 되돌리지 못한다 */
    @Transactional
    fun setEndsOn(teamId: Long, organizerUserId: Long, endsOn: LocalDate) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, organizerUserId)
        require(rawPurgeDay(endsOn).isAfter(today())) { "보관 기간이 이미 지난 날짜예요" }
        db.sql("update team set ends_on = ? where id = ?").params(endsOn, teamId).update()
    }

    /** 원문을 지울 날이 지난 팀인지(올리기를 막는 데 쓴다) */
    fun rawExpired(teamId: Long): Boolean {
        val endsOn = db.sql("select ends_on from team where id = ?").param(teamId)
            .query { rs, _ -> rs.getObject(1, LocalDate::class.java) }.list().firstOrNull() ?: return false
        return !today().isBefore(rawPurgeDay(endsOn))
    }

    /** 매일 새벽 3시: 기간이 지난 원문을 지우고, 1년 지난 팀을 지운다. (지운 메시지 수, 지운 팀 수) */
    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Seoul")
    @Transactional
    fun purge(): Pair<Int, Int> = purge(today())

    @Transactional
    fun purge(today: LocalDate): Pair<Int, Int> {
        val rawBefore = today.minusDays(1 + RAW_DAYS) // ends_on <= 이 날이면 rawPurgeDay(ends_on) <= today
        val msgs = db.sql("update message m set body = null, author_aliases = null from team t where m.team_id = t.id and t.ends_on <= ? and (m.body is not null or m.author_aliases is not null)")
            .param(rawBefore).update()
        val teams = db.sql("delete from team where ends_on <= ?").param(today.minusYears(TEAM_YEARS)).update()
        return msgs to teams
    }
}
