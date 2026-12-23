package kr.teamlog.team

import kr.teamlog.ledger.lockTeam
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.ZoneId

/** 끝나는 날이 지난 팀은 읽기 전용: 올리기·정리·확정·할 일 바꾸기를 막는다(끝나는 날 당일까지는 쓸 수 있음) */
fun JdbcClient.requireOpen(teamId: Long) {
    // R74: 지워진 팀이면 통과시키지 않는다(그사이 삭제된 팀에 쓰지 않게)
    val ended = sql("select ends_on < ? from team where id = ?").params(RetentionService.today(), teamId).query(Boolean::class.java).list().firstOrNull() ?: throw IllegalStateException("팀을 찾지 못했어요")
    check(!ended) { "끝난 팀이라 읽기만 할 수 있어요. 정리 담당이 끝나는 날을 늘리면 다시 쓸 수 있어요" }
    // R65: 삭제가 예약된 팀도 바꾸지 않는다(지워질 팀에 변경·알림을 만들지 않게). 취소하면 다시 쓸 수 있다
    val doomed = sql("select deletion_scheduled_at is not null from team where id = ?").param(teamId).query(Boolean::class.java).list().firstOrNull() ?: false
    check(!doomed) { "삭제가 예약된 팀이에요. 삭제를 취소하면 다시 쓸 수 있어요" }
}

/**
 * 보관 기간(기획안 6-2, R12 309줄):
 * - 팀 끝나는 날 다음 날부터 RAW_DAYS일 뒤: 원문 본문·인용(근거는 메시지 본문을 보여 줌)·다른 이름을 지운다. 결정·할 일 내용은 남긴다
 * - 끝나는 날부터 TEAM_YEARS년 뒤: 팀째 지운다
 * ponytail: 기준일 문구(다음 날 vs 당일)는 사용자 결정 대기. 바뀌면 rawPurgeDay만 고치면 된다
 */
@Service
class RetentionService(private val db: JdbcClient, private val members: MembershipService, private val tx: org.springframework.transaction.support.TransactionTemplate) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)
    companion object {
        const val RAW_DAYS = 30L
        const val TEAM_YEARS = 1L
        val ZONE: ZoneId = ZoneId.of("Asia/Seoul")
        fun rawPurgeDay(endsOn: LocalDate): LocalDate = endsOn.plusDays(1 + RAW_DAYS)
        fun teamPurgeDay(endsOn: LocalDate): LocalDate = endsOn.plusYears(TEAM_YEARS)
        fun today(): LocalDate = LocalDate.now(ZONE)
    }

    /**
     * 정리 담당이 끝나는 날을 바꾼다.
     * - 당기기: 원문 지우는 날이 오늘부터 7일 뒤 이후여야 한다(팀 삭제처럼 바로 되돌릴 수 없게 지우지 못하게)
     * - 늘리기: 한 번만, 지금 끝나는 날부터 최대 30일(기획안 292줄)
     * - 원문을 이미 지운 팀은 바꿀 수 없다(되살아난 것처럼 보이지 않게)
     */
    @Transactional
    /** 지금 끝내기: 서버(KST) 어제로. R83: 이미 끝난 팀이면 늘리기로 잘못 가지 않게 막는다 */
    fun endNow(teamId: Long, organizerUserId: Long) {
        members.requireOrganizer(teamId, organizerUserId)
        val cur = db.sql("select ends_on from team where id = ?").param(teamId).query(LocalDate::class.java).single()
        check(!cur.isBefore(today())) { "이미 끝난 팀이에요" }
        setEndsOn(teamId, organizerUserId, today().minusDays(1), endNow = true)
    }

    @Transactional // R89: 잠금이 요청 끝까지 유지되게
    fun setEndsOn(teamId: Long, organizerUserId: Long, endsOn: LocalDate, endNow: Boolean = false) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, organizerUserId)
        check(db.sql("select deletion_scheduled_at is null from team where id = ?").param(teamId).query(Boolean::class.java).single()) { "삭제가 예약된 팀이라 바꿀 수 없어요" } // R137
        val (cur, extended) = db.sql("select ends_on, ends_on_extended from team where id = ?").param(teamId)
            .query { rs, _ -> rs.getObject(1, LocalDate::class.java) to rs.getBoolean(2) }.single()
        check(today().isBefore(rawPurgeDay(cur))) { "보관 기간이 지나 원문을 지운 팀이라 끝나는 날을 바꿀 수 없어요. 이어 가려면 새 팀을 만들어 주세요" }
        when {
            endsOn == cur -> return
            endsOn.isBefore(cur) -> {
                require(endNow || !endsOn.isBefore(today())) { "끝나는 날은 오늘이나 그 뒤로 정해 주세요. 바로 끝내려면 '팀 끝내기'를 써 주세요" } // CR#98: 화면 min과 같게
                require(!rawPurgeDay(endsOn).isBefore(today().plusDays(7))) { "원문을 지우는 날이 7일 이상 남도록 정해 주세요" } // 어제로 당기기는 D9 '지금 끝내기'(정리 담당만)
            }
            else -> {
                check(!extended) { "끝나는 날은 한 번만 늘릴 수 있어요" }
                require(!endsOn.isAfter(cur.plusDays(30))) { "끝나는 날은 최대 30일까지 늘릴 수 있어요" }
                require(!endsOn.isBefore(today())) { "끝나는 날은 오늘이나 그 뒤로 정해 주세요" } // R137: 지난 날로 늘려 한 번뿐인 기회를 쓰지 않게
            }
        }
        db.sql("update team set ends_on = ?, ends_on_extended = ends_on_extended or ? where id = ?").params(endsOn, endsOn.isAfter(cur), teamId).update()
    }

    /** 원문을 지울 날이 지난 팀인지(올리기·정리를 막는 데 쓴다) */
    fun rawExpired(teamId: Long): Boolean {
        val endsOn = db.sql("select ends_on from team where id = ?").param(teamId)
            .query { rs, _ -> rs.getObject(1, LocalDate::class.java) }.list().firstOrNull() ?: return false
        return !today().isBefore(rawPurgeDay(endsOn))
    }

    /** 매일 새벽 3시: 기간이 지난 원문을 지우고, 1년 지난 팀을 지운다. (원문을 지운 팀 수, 지운 팀 수) */
    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Seoul")
    fun purge(): Pair<Int, Int> = purge(today())

    /** 팀마다 따로 잠그고 따로 커밋한다: 한 팀이 실패해도 나머지는 지워지고, 끝나는 날 변경과 겹치지 않게 */
    fun purge(today: LocalDate): Pair<Int, Int> {
        // 처리를 마친 열람·삭제 요청은 1년 뒤 지운다(처리 기록으로 그동안만 보관). 지난 인증 코드(하루)·끝난 세션도
        runCatching {
            db.sql("delete from data_request where done_at < now() - interval '1 year'").update()
            db.sql("delete from login_code where created_at < now() - interval '1 day'").update()
            db.sql("delete from login_fail where at < now() - interval '1 day'").update()
            db.sql("delete from ask_use where day < ?").param(today.minusDays(1)).update() // R112: 하루 한도엔 오늘 줄만 쓴다
            db.sql("delete from login_session where expires_at < now()").update()
        }
            .onFailure { log.error("요청 기록 삭제 실패 {}", it.javaClass.simpleName) }
        val ends = db.sql("select id, ends_on from team where ends_on < ?").param(today).query { rs, _ -> rs.getLong(1) to rs.getObject(2, LocalDate::class.java) }.list() // R119: 두 삭제일 모두 끝난 뒤라 끝난 팀만 본다. ponytail: 원문을 이미 지운 팀도 1년 동안 매일 다시 본다, 팀이 많아지면 지운 날을 기록
        var raw = 0
        var gone = 0
        for ((id, end) in ends) {
            runCatching {
                if (!today.isBefore(teamPurgeDay(end))) {
                    tx.executeWithoutResult {
                        db.lockTeam(id)
                        gone += db.sql("delete from team where id = ? and ends_on = ?").params(id, end).update()
                    }
                } else if (!today.isBefore(rawPurgeDay(end))) {
                    tx.executeWithoutResult {
                        db.lockTeam(id)
                        // 잠금을 기다리는 사이 끝나는 날이 바뀌었으면 건너뛴다
                        // R83: 대화 속 이름과 파서 키(작성자·본문 해시)도 원문이라 같이 지운다. msg_key는 not null·팀 안 유일이라 id로
                        val n = db.sql("update message m set body = null, author_aliases = null, author_name = '(지움)', msg_key = 'x' || m.id from team t where t.id = ? and t.ends_on = ? and m.team_id = t.id and (m.body is not null or m.author_aliases is not null or m.author_name <> '(지움)')")
                            .params(id, end).update()
                        // R83: 읽기만 하는 팀에 외부 서비스 접근권(봇 토큰)과 채널 연결을 남기지 않는다
                        if (db.sql("select count(*) from team where id = ? and ends_on = ?").params(id, end).query(Long::class.java).single() > 0)
                            for (tb in listOf("sync_gate", "slack_channel", "discord_channel", "slack_install", "discord_install", "member_account")) db.sql("delete from $tb where team_id = ?").param(id).update()
                        // 신고 메모도 원문처럼 개인정보가 담길 수 있어 같이 비운다
                        db.sql("update decision_report r set note = '' from team t where t.id = ? and t.ends_on = ? and r.team_id = t.id and r.note <> ''").params(id, end).update()
                        if (n > 0) raw++
                    }
                }
            }.onFailure { log.error("보관 기간 삭제 실패 team={} {}", id, it.javaClass.simpleName) }
        }
        return raw to gone
    }
}
