package kr.teamlog.team

import kr.teamlog.notice.notice
import kr.teamlog.ledger.lockTeam
import kr.teamlog.ledger.tryLockTeam
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

class AccessDenied(msg: String) : RuntimeException(msg)

data class Member(val id: Long, val teamId: Long, val userId: Long, val role: String, val status: String, val writtenName: String, val chatName: String?, val joinedOn: java.time.LocalDate? = null, val requestedAt: java.time.LocalDateTime? = null) // 요청한 때(KST)

/**
 * 승인제(기획안 5-1, 6-2):
 * - 링크로 들어온 사람은 PENDING. 정리 담당(ORGANIZER)이 승인해야 장부를 본다
 * - 승인 때 대화 속 이름을 연결한다. 한 이름에는 승인된 사람 한 명만
 * - 승인 전에는 멤버 목록·들어온 사람 수도 보여 주지 않는다 → 모든 읽기는 requireApproved를 거친다
 */
@Service
class MembershipService(private val db: JdbcClient, private val tx: org.springframework.transaction.support.TransactionTemplate) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private fun find(teamId: Long, userId: Long): Member? =
        db.sql("select id, team_id, user_id, role, status, written_name, chat_name from team_member where team_id = ? and user_id = ?")
            .params(teamId, userId)
            .query { rs, _ -> Member(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)) }
            .optional().orElse(null)

    @Transactional
    fun createTeam(name: String, creatorUserId: Long, creatorName: String, endsOn: java.time.LocalDate): Long {
        require(!endsOn.isBefore(RetentionService.today())) { "끝나는 날은 오늘 이후로 정해 주세요" }
        // 끝나는 날이 곧 지우는 날의 기준이라 상한을 둔다(학기 팀, 늘리기도 한 번 30일까지)
        require(!endsOn.isAfter(RetentionService.today().plusYears(1))) { "끝나는 날은 1년 안으로 정해 주세요" }
        require(name.trim().length in 1..50) { "팀 이름은 1~50자로 써 주세요" }
        require(creatorName.trim().length in 1..30) { "대화 속 이름은 1~30자로 써 주세요" }
        val teamId = db.sql("insert into team(name, ends_on) values (?, ?) returning id").params(name.trim(), endsOn).query(Long::class.java).single()
        db.sql("insert into team_member(team_id, user_id, role, status, written_name, chat_name, decided_at) values (?, ?, 'ORGANIZER', 'APPROVED', ?, ?, now())")
            .params(teamId, creatorUserId, creatorName.trim(), creatorName.trim()).update()
        return teamId
    }

    /**
     * 참여 링크(A8): 로그인 전에도 팀 이름과 정리 담당 이름만 보인다.
     * state: OPEN 들어갈 수 있음, ENDED 끝났거나 삭제 예약, CHANGED 정리 담당이 링크를 새로 만듦(A12b), NONE 없는 링크
     */
    fun invite(token: String): Map<String, Any?> {
        val row = db.sql(
            """select t.name, t.ends_on < ? or t.deletion_scheduled_at is not null,
                      (select coalesce(o.chat_name, o.written_name) from team_member o where o.team_id = t.id and o.role = 'ORGANIZER' and o.status = 'APPROVED' order by o.decided_at limit 1)
               from team t where t.invite_token = ?""",
        ).params(RetentionService.today(), token).query { rs, _ -> Triple(rs.getString(1), rs.getBoolean(2), rs.getString(3)) }.list().firstOrNull()
        if (row != null) return mapOf("state" to if (row.second) "ENDED" else "OPEN", "name" to row.first, "organizer" to row.third)
        val changed = db.sql("select count(*) from team where invite_prev = ?").param(token).query(Long::class.java).single() > 0
        return mapOf("state" to if (changed) "CHANGED" else "NONE")
    }

    /** 요청 확인·취소는 바로 전 링크로도 된다(기다리는 사이 정리 담당이 링크를 새로 만들어도). 새 요청은 지금 링크로만 */
    private fun teamOfAny(token: String) = db.sql("select id from team where invite_token = ? or invite_prev = ?").params(token, token).query(Long::class.java).list().firstOrNull()
        ?: throw AccessDenied("이 초대 링크는 더 쓸 수 없어요. 정리 담당에게 새 초대 링크를 받아 주세요")

    private fun teamOf(token: String) = db.sql("select id from team where invite_token = ?").param(token).query(Long::class.java).list().firstOrNull()
        ?: throw AccessDenied("이 초대 링크는 더 쓸 수 없어요. 정리 담당에게 새 초대 링크를 받아 주세요")

    /** 링크로 들어온 사람의 요청 상태(A11 기다리는 중, A12 거절·내보내짐). 승인됐을 때만 팀 번호를 준다 */
    fun myRequest(token: String, userId: Long): Map<String, Any?> {
        val teamId = teamOfAny(token)
        val m = db.sql("select status, written_name, requested_at from team_member where team_id = ? and user_id = ?").params(teamId, userId)
            .query { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getObject(3, java.time.OffsetDateTime::class.java)) }.list().firstOrNull()
        // R153: 다시 요청할 수 있는 때(requestJoin의 기다림과 같은 규칙). 지났으면 null
        val retryAt = db.sql(
            """select x from (select case when status in ('REJECTED', 'REMOVED') then decided_at + interval '1 day'
                                          when status = 'LEFT' and decided_at is null then requested_at + interval '1 hour' end x
                              from team_member where team_id = ? and user_id = ?) s where x > now()""",
        ).params(teamId, userId).query(java.time.OffsetDateTime::class.java).list().firstOrNull()
        return mapOf("status" to m?.first, "writtenName" to m?.second, "requestedAt" to m?.third, "retryAt" to retryAt, "teamId" to if (m?.first == "APPROVED") teamId else null)
    }

    /** 링크로 승인 요청. 끝난 팀·삭제 예약 팀은 받지 않는다 */
    @Transactional
    fun joinByInvite(token: String, userId: Long, writtenName: String) {
        val teamId = teamOf(token)
        db.lockTeam(teamId)
        teamOf(token) // 잠금을 기다리는 사이 링크를 새로 만들었으면 옛 링크로는 받지 않는다(resetInvite도 같은 잠금)
        db.requireOpen(teamId)
        check(db.sql("select deletion_scheduled_at is null from team where id = ?").param(teamId).query(Boolean::class.java).single()) { "삭제가 예약된 팀이라 들어갈 수 없어요" }
        // 링크가 퍼져 요청이 쏟아져도 정리 담당 화면이 묻히지 않게
        val pending = db.sql("select count(*) from team_member where team_id = ? and status = 'PENDING' and user_id <> ?").params(teamId, userId).query(Long::class.java).single()
        check(pending < 30) { "승인을 기다리는 사람이 너무 많아요. 정리 담당에게 알려 주세요" }
        requestJoin(teamId, userId, writtenName)
    }

    /** A11 요청 취소: 기다리는 요청만 */
    @Transactional
    fun cancelRequest(token: String, userId: Long) {
        val teamId = teamOfAny(token)
        // 취소 시각을 requested_at에 남겨 '취소한 뒤 한 시간'을 그때부터 센다
        db.sql("update team_member set status = 'LEFT', requested_at = now() where team_id = ? and user_id = ? and status = 'PENDING' returning id").params(teamId, userId)
            .query(Long::class.java).list().forEach { db.sql("delete from notice where member_id = ? and kind = 'JOIN_REQUEST'").param(it).update() }
    }

    /** D1 팀 정보: 이름 바꾸기(정리 담당, 끝난 팀은 읽기 전용) */
    @Transactional
    fun rename(teamId: Long, userId: Long, name: String) {
        db.lockTeam(teamId)
        requireOrganizer(teamId, userId)
        db.requireOpen(teamId)
        val n = name.trim()
        require(n.length in 1..50) { "팀 이름은 1~50자로 써 주세요" }
        db.sql("update team set name = ? where id = ?").params(n, teamId).update()
    }

    /** 정리 담당이 링크를 새로 만든다(A12b): 옛 링크로는 더 요청할 수 없다 */
    @Transactional
    fun resetInvite(teamId: Long, userId: Long): String {
        db.lockTeam(teamId) // 잠금 먼저, 그다음 권한(그사이 해임된 정리 담당이 새 링크를 받지 못하게)
        requireOrganizer(teamId, userId)
        db.requireOpen(teamId)
        return db.sql("update team set invite_prev = invite_token, invite_token = replace(gen_random_uuid()::text, '-', '') where id = ? returning invite_token")
            .param(teamId).query(String::class.java).single()
    }

    /** 팀원이 링크로 들어와 자기 이름을 적는다. 거절됐거나 내보내진 사람도 다시 요청할 수 있다(다시 승인 필요) */
    @Transactional
    fun requestJoin(teamId: Long, userId: Long, writtenName: String) {
        require(writtenName.isNotBlank()) { "이름을 적어 주세요" }
        require(writtenName.trim().length <= 30) { "이름은 30자까지 적어 주세요" }
        // R148: 탈퇴와 겹치면 탈퇴가 끝날 때까지 기다렸다가 막는다(지운 계정이 대기 요청으로 되살아나지 않게)
        check(db.sql("select 1 from app_user where id = ? and deleted_at is null for share").param(userId).query(Int::class.java).optional().isPresent) { "탈퇴한 계정이에요" }
        val existing = find(teamId, userId)
        if (existing != null && existing.status in setOf("APPROVED", "PENDING")) return
        // 다시 요청 도배 막기(정리 담당에게 알림이 쏟아지지 않게): 거절·내보내진 뒤 하루, 요청을 취소한 뒤 한 시간
        if (existing != null) {
            val wait = db.sql(
                """select case when status in ('REJECTED', 'REMOVED') and decided_at > now() - interval '1 day' then '거절되거나 내보내진 뒤 하루가 지나야 다시 요청할 수 있어요'
                               when status = 'LEFT' and decided_at is null and requested_at > now() - interval '1 hour' then '요청을 취소한 뒤 한 시간이 지나야 다시 요청할 수 있어요' end
                   from team_member where team_id = ? and user_id = ?""",
            ).params(teamId, userId).query(String::class.java).list().firstOrNull()
            check(wait == null) { wait!! }
        }
        if (existing == null && db.sql("select count(*) from team where id = ?").param(teamId).query(Long::class.java).single() == 0L) {
            throw AccessDenied("들어갈 수 없는 팀이에요. 초대 링크가 맞는지 정리 담당에게 물어봐 주세요")
        }
        // 나갔거나(LEFT) 거절·내보내진 사람은 같은 행을 되살린다. 역할은 초기화해 다시 승인받게 하고,
        // 대화 속 이름은 남긴다(승인 때 새로 정하고, 그 전에도 '내 메시지 빼기'·삭제 요청이 되게)
        db.sql(
            """insert into team_member(team_id, user_id, written_name) values (?, ?, ?)
               on conflict (team_id, user_id) do update set status = 'PENDING', role = 'MEMBER',
                   written_name = excluded.written_name, requested_at = now(), decided_by = null, decided_at = null,
                   was_removed = team_member.was_removed or team_member.status in ('REMOVED', 'REJECTED')
               where team_member.status in ('LEFT', 'REJECTED', 'REMOVED') returning id""",
        ).params(teamId, userId, writtenName.trim()).query(Long::class.java).optional().ifPresent {
            // 나갔다 다시 오면 같은 행이라 옛 요청·입장 알림은 지운다(두 줄로 보이지 않게)
            db.sql("delete from notice where member_id = ? and kind in ('JOIN_REQUEST', 'JOINED')").param(it).update()
            db.notice(teamId, "JOIN_REQUEST", memberId = it, actorId = it)
        }
    }

    /** 내가 승인된 팀 목록(로그인 직후 어느 팀으로 갈지): id, 이름, 내 역할, 끝나는 날, 삭제 예약 시각, 내 팀원 id */
    /** R163: 승인을 기다리는 팀(이름만). 시작 화면이 "아직 팀이 없어요"로만 보이지 않게. 링크는 주지 않는다(바뀐 초대 링크가 새지 않게) */
    fun myWaiting(userId: Long): List<String> =
        db.sql("select t.name from team t join team_member m on m.team_id = t.id where m.user_id = ? and m.status = 'PENDING' order by m.requested_at desc")
            .param(userId).query(String::class.java).list().filterNotNull()

    fun myTeams(userId: Long): List<Map<String, Any?>> =
        db.sql("""select t.id, t.name, m.role, t.ends_on, t.deletion_scheduled_at, m.id, t.ends_on_extended, t.noticed_at + interval '6 hours',
                         t.invite_token, t.anyone_approves from team t join team_member m on m.team_id = t.id
                  where m.user_id = ? and m.status = 'APPROVED' order by t.ends_on desc, t.id""").param(userId)
            .query { rs, _ -> mapOf("id" to rs.getLong(1), "name" to rs.getString(2), "role" to rs.getString(3),
                "endsOn" to rs.getObject(4, java.time.LocalDate::class.java), "deletionAt" to rs.getObject(5, java.time.OffsetDateTime::class.java), "memberId" to rs.getLong(6)).let { m ->
                    // 끝남·지우는 날은 서버(KST, RetentionService 규칙)가 정한다: 화면이 기기 시계·윤년 계산으로 어긋나지 않게
                    val ends = m["endsOn"] as java.time.LocalDate
                    m + mapOf("ended" to ends.isBefore(RetentionService.today()), "extended" to rs.getBoolean(7),
                        "uploadsFrom" to rs.getObject(8, java.time.OffsetDateTime::class.java), // 단톡에 알린 뒤 대화를 올릴 수 있는 때(알리기 전이면 null)
                        "invite" to rs.getString(9), // 참여 링크 토큰(승인된 팀원 모두. 새로 만들기는 정리 담당만)
                        "anyoneApproves" to rs.getBoolean(10),
                        "rawPurgeOn" to RetentionService.rawPurgeDay(ends), "teamPurgeOn" to RetentionService.teamPurgeDay(ends))
                } }.list()

    /** A6 단톡 고지: 처음 복사한 때만 남긴다(다시 복사해도 기다리는 시간이 늘지 않게) */
    @Transactional
    fun noticed(teamId: Long, userId: Long) {
        db.lockTeam(teamId)
        requireOrganizer(teamId, userId)
        db.requireOpen(teamId)
        db.sql("update team set noticed_at = coalesce(noticed_at, now()) where id = ?").param(teamId).update()
    }

    /** 승인된 팀원 목록(승인된 팀원만 본다): 멤버 화면(D2)과 회의 참석자 칩에 쓴다 */
    fun members(teamId: Long, userId: Long): List<Member> {
        requireApproved(teamId, userId)
        // W7 들어온 날: 승인된 날(KST)
        return db.sql("select id, team_id, user_id, role, status, written_name, chat_name, (decided_at at time zone 'Asia/Seoul')::date from team_member where team_id = ? and status = 'APPROVED' order by role, chat_name")
            .param(teamId).query { rs, _ -> Member(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getObject(8, java.time.LocalDate::class.java)) }.list()
    }

    fun requireApproved(teamId: Long, userId: Long): Member =
        find(teamId, userId)?.takeIf { it.status == "APPROVED" } ?: throw AccessDenied("승인된 팀원만 볼 수 있어요")

    fun requireOrganizer(teamId: Long, userId: Long): Member =
        requireApproved(teamId, userId).takeIf { it.role == "ORGANIZER" } ?: throw AccessDenied("정리 담당만 할 수 있어요. 정리 담당에게 부탁해 주세요")

    /** D4: 팀 설정이 '누구나'면 승인된 팀원 누구나, 아니면 정리 담당만 승인·거절 */
    fun requireApprover(teamId: Long, userId: Long): Member {
        val anyone = db.sql("select anyone_approves from team where id = ?").param(teamId).query(Boolean::class.java).list().firstOrNull() ?: false
        return if (anyone) requireApproved(teamId, userId) else requireOrganizer(teamId, userId)
    }

    @Transactional
    fun setAnyoneApproves(teamId: Long, userId: Long, anyone: Boolean) {
        db.lockTeam(teamId)
        requireOrganizer(teamId, userId)
        db.requireOpen(teamId)
        db.sql("update team set anyone_approves = ? where id = ?").params(anyone, teamId).update()
    }

    @Transactional
    fun approve(teamId: Long, organizerUserId: Long, memberId: Long, chatName: String) {
        db.lockTeam(teamId) // 잠금 먼저, 그다음 권한(그사이 나간 정리 담당이 승인하지 못하게)
        val by = requireApprover(teamId, organizerUserId)
        db.requireOpen(teamId)
        val name = chatName.trim()
        require(name.length in 1..50) { "대화 속 이름을 1~50자로 골라 주세요" }
        // D4 팀원이 승인할 때는 올린 대화에 있는 이름만: 남의 이름을 붙여 그 사람 메시지를 빼거나 확인하지 못하게(정리 담당은 그대로)
        if (by.role != "ORGANIZER") {
            require(db.sql("select count(*) from message where team_id = ? and author_name = ?").params(teamId, name).query(Long::class.java).single() > 0) { "올린 대화에 있는 이름으로 골라 주세요. 아직 대화가 없으면 정리 담당이 승인해요" }
            // R67: 적은 이름은 본인 확인이 아니라, 팀원은 전에 이 사람에게 이어졌던 이름으로 다시 들어오는 것만 승인한다.
            // 처음 잇는 이름은 정리 담당만(부계정에 남의 이름을 붙여 그 사람 메시지를 빼지 못하게)
            val before = db.sql("select chat_name from team_member where id = ? and team_id = ?").params(memberId, teamId).query(String::class.java).list().firstOrNull()
            require(before != null && kr.teamlog.ingest.normName(before) == kr.teamlog.ingest.normName(name)) { "처음 들어오는 사람은 정리 담당이 승인해요" }
            // R80: 내보내졌거나 거절됐던 사람을 팀원이 되돌리지 못하게
            require(db.sql("select not was_removed from team_member where id = ? and team_id = ?").params(memberId, teamId).query(Boolean::class.java).list().firstOrNull() ?: true) { "내보내졌거나 거절된 적이 있는 사람은 정리 담당이 승인해요" }
            // R111: 빼기 판정과 같은 normName으로(Hana를 뺐으면 hana로도 못 잇게)
            require(db.sql("select chat_name from opt_out where team_id = ?").param(teamId).query(String::class.java).list().none { it != null && kr.teamlog.ingest.normName(it) == kr.teamlog.ingest.normName(name) }) { "메시지를 뺀 이름이라 정리 담당이 승인해요" }
        }
        // R100: 없거나 이미 처리된 요청이면 이름 겹침보다 그 사실을 먼저 알린다
        check(db.sql("select exists(select 1 from team_member where id = ? and team_id = ? and status = 'PENDING')").params(memberId, teamId).query(Boolean::class.java).single()) { "승인할 요청이 없어요" }
        // 같은 대화 속 이름의 승인된 팀원이 이미 있으면 유일 인덱스로 500이 나지 않게 먼저 409
        // R89: 같은 사람 판정(빼기·근거 가리기)과 같은 normName으로 비교한다(Hana·hana를 둘 다 승인하면 한 사람의 빼기가 남의 메시지까지 지움)
        check(db.sql("select chat_name from team_member where team_id = ? and status = 'APPROVED' and chat_name is not null").param(teamId).query(String::class.java).list()
            .none { it != null && kr.teamlog.ingest.normName(it) == kr.teamlog.ingest.normName(name) }) { "대화 속 이름이 '$name'인 팀원이 이미 있어요" }
        val n = db.sql("update team_member set status = 'APPROVED', chat_name = ?, decided_by = ?, decided_at = now(), was_removed = false where id = ? and team_id = ? and status = 'PENDING'")
            .params(name, by.id, memberId, teamId).update()
        check(n == 1) { "승인할 요청이 없어요" }
        db.notice(teamId, "JOINED", memberId = memberId, actorId = by.id)
    }

    @Transactional
    fun reject(teamId: Long, organizerUserId: Long, memberId: Long) {
        db.lockTeam(teamId)
        val by = requireApprover(teamId, organizerUserId)
        db.requireOpen(teamId)
        val n = db.sql("update team_member set status = 'REJECTED', decided_by = ?, decided_at = now() where id = ? and team_id = ? and status = 'PENDING'")
            .params(by.id, memberId, teamId).update()
        check(n == 1) { "거절할 요청이 없어요" }
        db.sql("delete from notice where member_id = ? and kind = 'JOIN_REQUEST'").param(memberId).update()
    }

    /** 승인 대기 목록은 승인할 수 있는 사람만(D4) */
    fun pending(teamId: Long, organizerUserId: Long): List<Member> {
        requireApprover(teamId, organizerUserId)
        return db.sql("select id, team_id, user_id, role, status, written_name, chat_name, requested_at from team_member where team_id = ? and status = 'PENDING' order by requested_at")
            .param(teamId)
            .query { rs, _ -> Member(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), requestedAt = rs.getObject(8, java.time.OffsetDateTime::class.java)?.atZoneSameInstant(java.time.ZoneId.of("Asia/Seoul"))?.toLocalDateTime()) }
            .list()
    }

    /** A10 승인할 때 고를 대화 속 이름: 올린 대화의 작성자, 마지막 메시지 때(KST), 이미 팀원에 이어졌는지 */
    fun chatNames(teamId: Long, userId: Long): List<Map<String, Any?>> {
        requireApprover(teamId, userId)
        // 승인할 요청이 있을 때만(팀원 승인 모드에서 들어오지 않은 사람의 활동 시각이 늘 보이지 않게), 내 메시지 빼기 한 이름은 빼고
        if (db.sql("select count(*) from team_member where team_id = ? and status = 'PENDING'").param(teamId).query(Long::class.java).single() == 0L) return emptyList()
        // R111: 빼기·이어짐은 승인·업로드와 같은 normName으로 본다
        val n = { x: String -> kr.teamlog.ingest.normName(x) }
        val out = db.sql("select chat_name from opt_out where team_id = ?").param(teamId).query(String::class.java).list().filterNotNull().map(n).toSet()
        val linked = db.sql("select chat_name from team_member where team_id = ? and status = 'APPROVED' and chat_name is not null").param(teamId).query(String::class.java).list().filterNotNull().map(n).toSet()
        return db.sql("select m.author_name, max(m.at) from message m where m.team_id = ? and not m.excluded group by m.author_name order by max(m.at) desc")
            .param(teamId).query { rs, _ -> rs.getString(1) to rs.getObject(2, java.time.LocalDateTime::class.java) }.list()
            .filter { n(it.first) !in out }.take(200)
            .map { (name, at) -> mapOf("name" to name, "lastAt" to at, "linked" to (n(name) in linked)) }
    }

    private fun organizers(teamId: Long) =
        db.sql("select count(*) from team_member where team_id = ? and status = 'APPROVED' and role = 'ORGANIZER'").param(teamId).query(Long::class.java).single()

    // 아래 함수들은 팀 잠금을 먼저 잡고 그다음 권한을 본다: 잠금을 기다리는 사이 내보내지거나 해제된 사람이 한 번 더 행동하지 않게

    /** 나가기(멤버 누구나). 맡은 할 일은 담당 없음으로. 마지막 정리 담당은 다른 사람을 지정한 뒤에만 */
    @Transactional
    fun leave(teamId: Long, userId: Long) {
        db.lockTeam(teamId)
        val me = requireApproved(teamId, userId)
        if (me.role == "ORGANIZER" && organizers(teamId) == 1L) throw IllegalStateException(
            // R94: 혼자 남은 팀이면 할 일은 팀 삭제
            if (db.sql("select count(*) from team_member where team_id = ? and status = 'APPROVED'").param(teamId).query(Long::class.java).single() == 1L) (if (db.sql("select deletion_scheduled_at is not null from team where id = ?").param(teamId).query(Boolean::class.java).single()) "혼자 남은 팀은 나갈 수 없어요. 삭제가 예약돼 있어 그때 팀이 지워져요" else "혼자 남은 팀은 나갈 수 없어요. 팀 설정에서 팀을 삭제해 주세요")
            else "다른 팀원을 정리 담당으로 지정한 뒤 나갈 수 있어요")
        db.sql("update team_member set status = 'LEFT', role = 'MEMBER', decided_at = now() where id = ? and status = 'APPROVED'").param(me.id).update()
        db.sql("update todo set owner_id = null where owner_id = ? and not done").param(me.id).update()
    }

    /** 내보내기(정리 담당). 접근이 바로 끊긴다. 하루 뒤 링크로 다시 요청할 수 있고 다시 승인이 있어야 들어온다(D3 안내와 같음). 맡은 할 일은 담당 없음으로. 마지막 정리 담당은 내보낼 수 없다 */
    @Transactional
    fun remove(teamId: Long, organizerUserId: Long, memberId: Long) {
        db.lockTeam(teamId)
        val me = requireOrganizer(teamId, organizerUserId)
        require(memberId != me.id) { "나 자신은 내보낼 수 없어요. 팀에서 나가려면 팀 탭의 '팀 나가기'를 눌러 주세요" }
        val role = db.sql("select role from team_member where id = ? and team_id = ? and status = 'APPROVED'").params(memberId, teamId)
            .query { rs, _ -> rs.getString(1) }.list().firstOrNull() ?: throw IllegalArgumentException("팀원을 찾지 못했어요")
        if (role == "ORGANIZER" && organizers(teamId) == 1L) throw IllegalStateException("정리 담당은 한 명 이상 있어야 해요")
        db.sql("update team_member set status = 'REMOVED', role = 'MEMBER', decided_by = ?, decided_at = now() where id = ?").params(me.id, memberId).update()
        db.sql("update todo set owner_id = null where owner_id = ? and not done").param(memberId).update()
    }

    /** 정리 담당 지정·해제(정리 담당). 마지막 정리 담당은 해제할 수 없다 */
    @Transactional
    fun setRole(teamId: Long, organizerUserId: Long, memberId: Long, organizer: Boolean) {
        db.lockTeam(teamId)
        requireOrganizer(teamId, organizerUserId)
        val role = if (organizer) "ORGANIZER" else "MEMBER"
        val cur = db.sql("select role from team_member where id = ? and team_id = ? and status = 'APPROVED'").params(memberId, teamId)
            .query { rs, _ -> rs.getString(1) }.list().firstOrNull() ?: throw IllegalArgumentException("팀원을 찾지 못했어요")
        if (cur == role) return
        if (!organizer && organizers(teamId) == 1L) throw IllegalStateException("정리 담당은 한 명 이상 있어야 해요")
        db.sql("update team_member set role = ? where id = ?").params(role, memberId).update()
    }

    /** 팀 삭제 예약: 7일 뒤 지운다(기획안 6-2). 이미 예약돼 있으면 그 시각 그대로. 돌려주는 값 = 지워지는 시각 */
    @Transactional
    fun scheduleDeletion(teamId: Long, organizerUserId: Long): java.time.OffsetDateTime {
        db.lockTeam(teamId)
        val me = requireOrganizer(teamId, organizerUserId)
        val was = db.sql("select deletion_scheduled_at is not null from team where id = ?").param(teamId).query { rs, _ -> rs.getBoolean(1) }.single()
        val at = db.sql("update team set deletion_scheduled_at = coalesce(deletion_scheduled_at, now() + interval '7 days') where id = ? returning deletion_scheduled_at")
            .param(teamId).query { rs, _ -> rs.getObject(1, java.time.OffsetDateTime::class.java) }.single()
        // 한 사람이 몰래 지우지 못하게 팀원 모두에게 알린다(처음 예약할 때만)
        if (!was) db.notice(teamId, "DELETION", actorId = me.id, memberId = me.id, value = at.atZoneSameInstant(java.time.ZoneId.of("Asia/Seoul")).toLocalDate().toString())
        return at
    }

    /** 삭제 예약 취소(정리 담당 누구나). 예약 시각이 이미 지났으면 취소할 수 없다 */
    @Transactional
    fun cancelDeletion(teamId: Long, organizerUserId: Long) {
        db.lockTeam(teamId)
        val me = requireOrganizer(teamId, organizerUserId)
        // R137: 예약이 없으면(두 사람이 같이 누름) 알림 없이 그대로
        if (db.sql("select deletion_scheduled_at is null from team where id = ?").param(teamId).query(Boolean::class.java).single()) return
        val n = db.sql("update team set deletion_scheduled_at = null where id = ? and deletion_scheduled_at > now()").param(teamId).update()
        if (n == 0) throw IllegalStateException("삭제 시각이 지나 취소할 수 없어요. 필요한 기록은 새 팀에 다시 올려 주세요")
        db.sql("delete from notice where team_id = ? and kind = 'DELETION'").param(teamId).update() // 취소되면 예약 알림도 거둔다
        // R94: 예약 알림을 받은 팀원이 취소된 것도 알게(새 종류 대신 값으로 구분)
        db.notice(teamId, "DELETION", actorId = me.id, memberId = me.id, value = "CANCELED")
    }

    /** 삭제 예약 시각(승인된 팀원 누구나 볼 수 있다: 정리 담당 한 명이 몰래 지우지 못하게). 없으면 null */
    fun deletionScheduledAt(teamId: Long, userId: Long): java.time.OffsetDateTime? {
        requireApproved(teamId, userId)
        return db.sql("select deletion_scheduled_at from team where id = ?").param(teamId)
            .query { rs, _ -> rs.getObject(1, java.time.OffsetDateTime::class.java) }.list().firstOrNull()
    }

    /** "내 메시지 빼기"는 나가거나 내보내진 뒤에도 할 수 있다(기획안: 탈퇴자·내보내진 사람도 요청 가능). 대화 속 이름이 연결됐던 사람만 */
    /** 팀원 id로: 지금이나 예전 팀원(대화 속 이름이 있던 사람) */
    fun requireFormerOrCurrentMember(teamId: Long, memberId: Long): Member =
        db.sql("select id, team_id, user_id, role, status, written_name, chat_name from team_member where team_id = ? and id = ?").params(teamId, memberId)
            .query { rs, _ -> Member(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)) }.list().firstOrNull()
            ?.takeIf { it.status in setOf("APPROVED", "LEFT", "REMOVED", "REJECTED") && it.chatName != null } ?: throw IllegalArgumentException("없는 팀원이에요")

    /** P5 팀 고르기: 대화 속 이름이 연결된 적 있는 팀(나간 팀 포함, 지워진 팀 제외) */
    fun chatTeams(userId: Long): List<Map<String, Any?>> =
        db.sql("""select t.id, t.name, m.chat_name, m.status from team_member m join team t on t.id = m.team_id
                  where m.user_id = ? and m.chat_name is not null and m.status in ('APPROVED', 'LEFT', 'REMOVED', 'REJECTED', 'PENDING') order by t.id desc""").param(userId)
            .query { rs, _ -> mapOf("id" to rs.getLong(1), "name" to rs.getString(2), "chatName" to rs.getString(3), "left" to (rs.getString(4) != "APPROVED" && rs.getString(4) != "PENDING")) }.list()

    /** P3: 탈퇴 전에 정리 담당을 넘겨야 하는 팀(다른 승인 팀원이 있고 정리 담당이 나 혼자, 끝나거나 삭제 예약된 팀 제외). withdraw와 같은 조건 */
    fun withdrawBlockers(userId: Long): List<Map<String, Any?>> =
        db.sql("""select t.id, t.name from team_member m join team t on t.id = m.team_id
                  where m.user_id = ? and m.status = 'APPROVED' and m.role = 'ORGANIZER' and t.ends_on >= ? and t.deletion_scheduled_at is null
                    and exists (select 1 from team_member o where o.team_id = t.id and o.status = 'APPROVED' and o.id <> m.id)
                    and (select count(*) from team_member o where o.team_id = t.id and o.status = 'APPROVED' and o.role = 'ORGANIZER') = 1
                  order by t.id""").params(userId, RetentionService.today())
            .query { rs, _ -> mapOf("id" to rs.getLong(1), "name" to rs.getString(2)) }.list()

    fun requireFormerOrCurrent(teamId: Long, userId: Long): Member =
        find(teamId, userId)?.takeIf { it.status in setOf("APPROVED", "LEFT", "REMOVED", "PENDING", "REJECTED") && it.chatName != null }
            ?: throw AccessDenied("이 팀의 대화 속 이름이 연결된 적이 없어요")

    /** 예약 시각이 지난 팀을 지운다(원문·장부·할 일은 외래 키 cascade). 지운 팀 수 */
    // ponytail: 백업 30일 안 삭제는 DB 백업 보관 설정으로(코드 밖)
    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 * * * *", zone = "Asia/Seoul")
    fun purgeDeletedTeams(): Int {
        // 팀마다 잠금을 잡고 따로 지운다(정리·올리기가 쓰는 도중 끼어들지 않게, 한 팀이 실패해도 다음 팀은)
        val ids = db.sql("select id from team where deletion_scheduled_at <= now()").query(Long::class.java).list().filterNotNull()
        var gone = 0
        for (id in ids) runCatching {
            tx.execute {
                // CR#93: 다른 일이 이 팀을 잡고 있으면 기다리지 않고 다음 시간에(뒤 팀들의 삭제가 밀리지 않게)
                if (!db.tryLockTeam(id)) 0
                else db.sql("delete from team where id = ? and deletion_scheduled_at <= now()").param(id).update() // 그사이 취소됐으면 건너뜀
            } ?: 0
        }.onSuccess { gone += it }.onFailure { log.error("예약 삭제 실패 team={}: {}", id, it.javaClass.simpleName) }
        return gone
    }
}
