package kr.teamlog.team

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest
@Testcontainers
class MembershipServiceTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var svc: MembershipService
    @Autowired lateinit var db: JdbcClient
    @Autowired lateinit var notices: kr.teamlog.notice.NoticeService

    private fun user(name: String) =
        db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$name-${System.nanoTime()}@ex.test", name).query(Long::class.java).single()

    private var minjae = 0L
    private var harin = 0L
    private var team = 0L

    @BeforeEach
    fun setUp() {
        minjae = user("민재"); harin = user("하린")
        team = svc.createTeam("도시재생 캡스톤 3조", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
    }

    @Test
    fun `승인 전에는 장부를 볼 수 없고 승인 뒤엔 볼 수 있다`() {
        svc.requestJoin(team, harin, "하린")
        assertFailsWith<AccessDenied> { svc.requireApproved(team, harin) }
        val req = svc.pending(team, minjae).single()
        svc.approve(team, minjae, req.id, "하린")
        assertEquals("하린", svc.requireApproved(team, harin).chatName)
    }

    @Test
    fun `멤버는 승인할 수 없고 승인 대기 목록도 못 본다`() {
        val dy = user("도윤")
        svc.requestJoin(team, harin, "하린")
        svc.approve(team, minjae, svc.pending(team, minjae).single().id, "하린")
        svc.requestJoin(team, dy, "도윤")
        assertFailsWith<AccessDenied> { svc.pending(team, harin) }
        assertFailsWith<AccessDenied> { svc.approve(team, harin, 1, "도윤") }
    }

    @Test
    fun `팀 만들 때 끝나는 날은 1년 안, 이름은 길이 제한`() {
        val today = RetentionService.today()
        assertFailsWith<IllegalArgumentException> { svc.createTeam("길게", minjae, "민재", today.plusYears(1).plusDays(1)) }
        assertFailsWith<IllegalArgumentException> { svc.createTeam("가".repeat(51), minjae, "민재", today.plusMonths(1)) }
        assertFailsWith<IllegalArgumentException> { svc.createTeam("팀", minjae, "가".repeat(31), today.plusMonths(1)) }
        svc.createTeam("1년 꽉", minjae, "민재", today.plusYears(1))
    }

    @Test
    fun `팀 이름은 정리 담당만 1~50자로 바꾼다`() {
        svc.requestJoin(team, harin, "하린")
        svc.approve(team, minjae, svc.pending(team, minjae).single().id, "하린")
        assertFailsWith<AccessDenied> { svc.rename(team, harin, "새 이름") }
        assertFailsWith<IllegalArgumentException> { svc.rename(team, minjae, "  ") }
        svc.rename(team, minjae, "  캡스톤 3조 (최종)  ")
        assertEquals("캡스톤 3조 (최종)", db.sql("select name from team where id = ?").param(team).query(String::class.java).single())
        assertFailsWith<IllegalArgumentException> { svc.rename(team, minjae, "가".repeat(51)) }
        db.sql("update team set deletion_scheduled_at = now() + interval '7 days' where id = ?").param(team).update()
        assertFailsWith<IllegalStateException> { svc.rename(team, minjae, "다른 이름") } // R105: 삭제 예약 팀은 못 바꾼다
    }

    @Test
    fun `대화 속 이름 하나에는 승인된 사람 한 명만`() {
        val fake = user("가짜하린")
        svc.requestJoin(team, harin, "하린")
        svc.requestJoin(team, fake, "하린")
        val (a, b) = svc.pending(team, minjae)
        svc.approve(team, minjae, a.id, "하린")
        assertFailsWith<IllegalStateException> { svc.approve(team, minjae, b.id, "하린") } // 500 대신 409
        assertFailsWith<IllegalStateException> { svc.approve(team, minjae, b.id, "하 린") } // R89: 빼기와 같은 기준(공백·대소문자 무시)으로 같은 이름
    }

    @Test
    fun `거절된 사람은 다시 요청하면 다시 승인을 기다린다(A12)`() {
        svc.requestJoin(team, harin, "하린")
        svc.reject(team, minjae, svc.pending(team, minjae).single().id)
        assertFailsWith<IllegalStateException> { svc.requestJoin(team, harin, "하린2") } // 하루 안에는 다시 못 한다
        db.sql("update team_member set decided_at = now() - interval '25 hours' where user_id = ?").param(harin).update()
        svc.requestJoin(team, harin, "하린2")
        assertEquals("하린2", svc.pending(team, minjae).single().writtenName)
    }

    @Test
    fun `참여 링크는 무작위 토큰, 새로 만들면 옛 링크는 막히고 요청·취소·상태를 본다`() {
        val token = svc.myTeams(minjae).first { it["id"] == team }["invite"] as String
        assertTrue(token.length == 32 && token.all { it in "0123456789abcdef" })
        assertEquals(mapOf("state" to "OPEN", "name" to "도시재생 캡스톤 3조", "organizer" to "민재"), svc.invite(token))
        assertEquals(mapOf("state" to "NONE"), svc.invite("nope"))
        assertEquals(null, svc.myRequest(token, harin)["status"])
        svc.joinByInvite(token, harin, "하린")
        assertEquals("PENDING", svc.myRequest(token, harin)["status"])
        assertEquals(1, svc.myWaiting(harin).size) // R163: 시작 화면에 기다리는 팀
        assertEquals(null, svc.myRequest(token, harin)["teamId"]) // 승인 전엔 팀 번호도 안 준다
        db.sql("update team_member set requested_at = now() - interval '2 hours' where user_id = ?").param(harin).update() // 오래전에 보낸 요청이어도
        svc.cancelRequest(token, harin)
        assertEquals("LEFT", svc.myRequest(token, harin)["status"])
        assertFailsWith<IllegalStateException> { svc.joinByInvite(token, harin, "하린") } // 취소하고 바로 다시는 못 한다
        kotlin.test.assertNotNull(svc.myRequest(token, harin)["retryAt"]) // R153: 언제부터 되는지 미리 알려 준다
        db.sql("update team_member set requested_at = now() - interval '2 hours' where user_id = ?").param(harin).update()
        assertEquals(null, svc.myRequest(token, harin)["retryAt"])
        assertEquals(0, svc.pending(team, minjae).size)
        assertFailsWith<AccessDenied> { svc.resetInvite(team, harin) } // 정리 담당만
        val fresh = svc.resetInvite(team, minjae)
        assertEquals("CHANGED", svc.invite(token)["state"])
        assertFailsWith<AccessDenied> { svc.joinByInvite(token, harin, "하린") }
        svc.joinByInvite(fresh, harin, "하린")
        svc.approve(team, minjae, svc.pending(team, minjae).single().id, "하린")
        assertEquals(team, svc.myRequest(fresh, harin)["teamId"])
        assertEquals(svc.myTeams(minjae).first()["invite"], svc.myTeams(harin).first()["invite"]) // 승인된 팀원도 링크를 복사해 줄 수 있다(D1m, 들어오려면 승인 필요)
    }

    @Test
    fun `나갔다 다시 오면 역할은 초기화해 다시 승인받고, 대화 속 이름은 남아 빼기를 할 수 있다`() {
        val dy = user("도윤")
        svc.requestJoin(team, dy, "도윤")
        svc.approve(team, minjae, svc.pending(team, minjae).single().id, "도윤")
        db.sql("update team_member set role = 'ORGANIZER', status = 'LEFT' where user_id = ?").param(dy).update()
        svc.requestJoin(team, dy, "도윤2")
        val again = svc.pending(team, minjae).single()
        assertEquals("MEMBER", again.role)
        assertEquals("도윤", again.chatName)
        assertFailsWith<AccessDenied> { svc.requireApproved(team, dy) }
        svc.requireFormerOrCurrent(team, dy) // 승인 전에도 내 메시지 빼기
    }

    @Test
    fun `D4 - 누구나 승인으로 바꾸면 팀원도 승인할 수 있고, 바꾸기는 정리 담당만`() {
        joinHarin()
        val third = user("지민")
        svc.requestJoin(team, third, "지민")
        assertFailsWith<AccessDenied> { svc.pending(team, harin) }
        assertFailsWith<AccessDenied> { svc.setAnyoneApproves(team, harin, true) }
        svc.setAnyoneApproves(team, minjae, true)
        assertEquals(true, svc.myTeams(harin).single { it["id"] == team }["anyoneApproves"])
        val p = svc.pending(team, harin).single().id
        assertFailsWith<IllegalArgumentException> { svc.approve(team, harin, p, "지민") } // 팀원은 올린 대화에 있는 이름만
        val src = db.sql("insert into source(team_id, kind) values (?, 'PASTE') returning id").param(team).query(Long::class.java).single()
        db.sql("insert into message(team_id, source_id, msg_key, author_name, at, seq, body) values (?, ?, 'k1', '지민', now(), 1, '안녕')").params(team, src).update()
        assertEquals(listOf("지민" to false), svc.chatNames(team, harin).map { it["name"] to it["linked"] }) // A10 고를 이름
        assertFailsWith<IllegalArgumentException> { svc.approve(team, harin, p, "지민") } // R67: 처음 잇는 이름은 정리 담당만
        db.sql("update team_member set chat_name = '지민' where id = ?").param(p).update() // 전에 '지민'으로 있다 나간 사람이 다시 들어오는 경우
        svc.approve(team, harin, p, "지민")
        svc.requireApproved(team, third)
        assertEquals(0, svc.chatNames(team, harin).size) // 승인할 요청이 없으면 이름도 내주지 않는다
        val alt = user("부계정")
        svc.requestJoin(team, alt, "아무개")
        db.sql("insert into message(team_id, source_id, msg_key, author_name, at, seq, body) values (?, ?, 'k2', '서연', now(), 2, '안녕')").params(team, src).update()
        assertFailsWith<IllegalArgumentException> { svc.approve(team, harin, svc.pending(team, harin).single().id, "서연") } // R65: 적은 이름과 다른 이름은 정리 담당만
    }

    @Test
    fun `승인할 요청이 없으면 이름 목록은 비고, 빼기한 이름과 빠진 글의 이름은 목록에 나오지 않는다`() {
        joinHarin()
        val src = db.sql("insert into source(team_id, kind) values (?, 'PASTE') returning id").param(team).query(Long::class.java).single()
        fun msg(key: String, name: String, seq: Int, excluded: Boolean = false) =
            db.sql("insert into message(team_id, source_id, msg_key, author_name, at, seq, body, excluded) values (?, ?, ?, ?, now(), ?, '안녕', ?)").params(team, src, key, name, seq, excluded).update()
        msg("k1", "소연", 1); msg("k2", "서연", 2); msg("k3", "도윤", 3, excluded = true)
        db.sql("insert into opt_out(team_id, chat_name) values (?, '소연')").param(team).update()
        assertEquals(emptyList(), svc.chatNames(team, minjae)) // 승인 대기가 없으면 활동 이름을 내주지 않는다
        svc.requestJoin(team, user("지민"), "지민")
        assertEquals(listOf("서연"), svc.chatNames(team, minjae).map { it["name"] }) // 소연(빼기)·도윤(빠진 글)은 없다
        assertFailsWith<AccessDenied> { svc.chatNames(team, harin) } // 팀원 승인 모드가 아니면 팀원은 못 본다
    }

    @Test
    fun `누구나 승인이 꺼져 있으면 팀원은 거절도 못 하고, 켜면 할 수 있다`() {
        joinHarin()
        val third = user("지민"); svc.requestJoin(team, third, "지민")
        val p = svc.pending(team, minjae).single().id
        assertFailsWith<AccessDenied> { svc.reject(team, harin, p) }
        svc.setAnyoneApproves(team, minjae, true)
        svc.reject(team, harin, p)
        assertEquals("REJECTED", db.sql("select status from team_member where id = ?").param(p).query(String::class.java).single())
    }

    private fun joinHarin(): Long {
        svc.requestJoin(team, harin, "하린")
        val id = svc.pending(team, minjae).single().id
        svc.approve(team, minjae, id, "하린")
        return id
    }

    private fun todoOwner(task: String) = db.sql("select owner_id from todo where team_id = ? and task = ?").params(team, task)
        .query { rs, _ -> rs.getObject(1) as Long? }.list().first()

    @Test
    fun `나가면 할 일 담당이 비고, 마지막 정리 담당은 지정 전엔 못 나간다`() {
        val h = joinHarin()
        db.sql("insert into todo(team_id, task, owner_id) values (?, '발표 자료', ?)").params(team, h).update()
        assertFailsWith<IllegalStateException> { svc.leave(team, minjae) }
        svc.leave(team, harin)
        assertFailsWith<AccessDenied> { svc.requireApproved(team, harin) }
        kotlin.test.assertNull(todoOwner("발표 자료"))
        svc.requestJoin(team, harin, "하린") // 나간 사람은 다시 승인 요청할 수 있다
        assertEquals("PENDING", svc.pending(team, minjae).single().status)
    }

    @Test
    fun `정리 담당 지정 뒤 나갈 수 있고, 마지막 정리 담당은 해제할 수 없다`() {
        val h = joinHarin()
        assertFailsWith<AccessDenied> { svc.setRole(team, harin, h, true) }
        val me = svc.requireApproved(team, minjae).id
        assertFailsWith<IllegalStateException> { svc.setRole(team, minjae, me, false) }
        svc.setRole(team, minjae, h, true)
        svc.leave(team, minjae)
        assertEquals("ORGANIZER", svc.requireApproved(team, harin).role)
    }

    @Test
    fun `내보내면 바로 끊기고, 다시 요청하면 승인을 다시 받아야 한다`() {
        val h = joinHarin()
        assertFailsWith<AccessDenied> { svc.remove(team, harin, svc.requireApproved(team, minjae).id) }
        svc.remove(team, minjae, h)
        assertFailsWith<AccessDenied> { svc.requireApproved(team, harin) }
        db.sql("update team_member set decided_at = now() - interval '25 hours' where user_id = ?").param(harin).update()
        svc.requestJoin(team, harin, "하린")
        assertFailsWith<AccessDenied> { svc.requireApproved(team, harin) } // 요청만으로는 못 들어온다
        assertEquals(1, svc.pending(team, minjae).size)
    }

    @Test
    fun `삭제 예약은 7일 뒤, 취소할 수 있고, 시각이 지나면 팀째 지워진다`() {
        joinHarin()
        assertFailsWith<AccessDenied> { svc.scheduleDeletion(team, harin) }
        val at = svc.scheduleDeletion(team, minjae)
        assert(at.isAfter(java.time.OffsetDateTime.now().plusDays(6)))
        assertEquals(at, svc.scheduleDeletion(team, minjae)) // 다시 눌러도 미뤄지지 않는다
        // 팀원에게는 삭제 예약 알림이 한 번 보인다(삭제 예약 팀의 다른 알림은 숨겨도)
        assertEquals(listOf("DELETION"), notices.list(harin).filter { it.teamId == team }.map { it.kind })
        svc.cancelDeletion(team, minjae)
        assertEquals(listOf("CANCELED"), notices.list(harin).filter { it.teamId == team && it.kind == "DELETION" }.map { it.value }) // 예약 알림은 거두고 취소 알림 하나
        svc.purgeDeletedTeams() // 다른 테스트의 팀이 지워질 수 있어 건수는 보지 않는다
        assertEquals(1L, db.sql("select count(*) from team where id = ?").param(team).query(Long::class.java).single())
        assertEquals(0L, db.sql("select count(*) from team where id = ? and deletion_scheduled_at is not null").param(team).query(Long::class.java).single())
        db.sql("update team set deletion_scheduled_at = now() - interval '1 minute' where id = ?").param(team).update()
        db.sql("insert into todo(team_id, task) values (?, 'x')").param(team).update()
        svc.purgeDeletedTeams()
        assertEquals(0L, db.sql("select count(*) from team where id = ?").param(team).query(Long::class.java).single())
        assertEquals(0L, db.sql("select count(*) from todo where team_id = ?").param(team).query(Long::class.java).single())
    }

    @Test
    fun `R13 - 내보내진 뒤 나가기로 상태를 바꿀 수 없고, 지난 삭제 예약은 취소 못 한다`() {
        val h = joinHarin()
        svc.remove(team, minjae, h)
        assertFailsWith<AccessDenied> { svc.leave(team, harin) }
        assertEquals("REMOVED", db.sql("select status from team_member where id = ?").param(h).query(String::class.java).single())
        svc.scheduleDeletion(team, minjae)
        db.sql("update team set deletion_scheduled_at = now() - interval '1 minute' where id = ?").param(team).update()
        assertFailsWith<IllegalStateException> { svc.cancelDeletion(team, minjae) }
    }

    @Test
    fun `링크로는 끝난 팀과 삭제 예약 팀에 못 들어가고, 대기가 30명이면 더 받지 않는다`() {
        val token = { db.sql("select invite_token from team where id = ?").param(team).query(String::class.java).single() }
        repeat(30) { svc.joinByInvite(token(), user("대기$it"), "대기$it") }
        val late = user("늦은")
        assertFailsWith<IllegalStateException> { svc.joinByInvite(token(), late, "늦은") }
        db.sql("delete from team_member where team_id = ? and status = 'PENDING'").param(team).update()
        db.sql("update team set deletion_scheduled_at = now() + interval '7 days' where id = ?").param(team).update()
        assertFailsWith<IllegalStateException> { svc.joinByInvite(token(), late, "늦은") } // 삭제 예약 팀
        db.sql("update team set deletion_scheduled_at = null, ends_on = current_date - 1 where id = ?").param(team).update()
        assertFailsWith<IllegalStateException> { svc.joinByInvite(token(), late, "늦은") }
    }
}
