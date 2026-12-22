package kr.teamlog.notice

import kr.teamlog.team.MembershipService
import kr.teamlog.team.RetentionService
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

@SpringBootTest
@Testcontainers
class NoticeDueTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var notices: NoticeService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient

    private fun user(n: String) = db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$n${System.nanoTime()}@ex.test", n).query(Long::class.java).single()
    private fun todo(team: Long, task: String, owner: Long?, due: java.time.LocalDate, done: Boolean = false) =
        db.sql("insert into todo(team_id, task, owner_id, due, done) values (?, ?, ?, ?, ?) returning id").params(listOf<Any?>(team, task, owner, due, done)).query(Long::class.java).single()

    @Test
    fun `R162 - 팀 기록 삭제 30일 전부터 팀원마다 한 번 알린다`() {
        val today = RetentionService.today()
        val mj = user("민재")
        val soon = members.createTeam("곧", mj, "민재", today.plusMonths(4))
        db.sql("update team set ends_on = ? where id = ?").params(today.minusYears(1).plusDays(20), soon).update() // 지우는 날이 20일 뒤
        val far = members.createTeam("멀다", mj, "민재", today.plusMonths(4))
        db.sql("update team set ends_on = ? where id = ?").params(today.minusYears(1).plusDays(40), far).update()
        notices.purgeSoon(today); notices.purgeSoon(today)
        val rows = db.sql("select team_id, on_date from notice where kind = 'PURGE_SOON' and team_id in (?, ?)").params(soon, far)
            .query { rs, _ -> rs.getLong(1) to rs.getObject(2, java.time.LocalDate::class.java) }.list()
        assertEquals(listOf(soon to today.minusYears(1).plusDays(20).plusYears(1)), rows)
        assertEquals(1, notices.list(mj).count { it.kind == "PURGE_SOON" })
    }

    @Test
    fun `마감 하루 전 알림은 끝난·삭제 예약 팀과 나간 담당에게는 만들지 않는다`() {
        val today = RetentionService.today()
        val tomorrow = today.plusDays(1)
        val mj = user("민재"); val hr = user("하린")
        val team = members.createTeam("t", mj, "민재", today.plusMonths(4))
        members.requestJoin(team, hr, "하린")
        members.approve(team, mj, members.pending(team, mj).single().id, "하린")
        val mjId = members.requireApproved(team, mj).id
        val hrId = members.requireApproved(team, hr).id
        val ok = todo(team, "정상", mjId, tomorrow)
        val left = todo(team, "나간 담당", hrId, tomorrow)
        todo(team, "완료", mjId, tomorrow, done = true)
        todo(team, "담당 없음", null, tomorrow)
        db.sql("update team_member set status = 'LEFT' where id = ?").param(hrId).update()
        val deleted = members.createTeam("d", mj, "민재", today.plusMonths(4))
        val dTodo = todo(deleted, "삭제 예약", members.requireApproved(deleted, mj).id, tomorrow)
        db.sql("update team set deletion_scheduled_at = now() where id = ?").param(deleted).update()
        val ended = members.createTeam("e", mj, "민재", today.plusMonths(4))
        val eTodo = todo(ended, "끝난 팀", members.requireApproved(ended, mj).id, tomorrow)
        db.sql("update team set ends_on = ? where id = ?").params(today.minusDays(1), ended).update()

        notices.dueSoon(today); notices.dueSoon(today)
        val rows = { db.sql("select todo_id, on_date from notice where kind = 'DUE_SOON' and team_id in (?, ?, ?) order by id").params(team, deleted, ended)
            .query { rs, _ -> rs.getLong(1) to rs.getObject(2, java.time.LocalDate::class.java) }.list() }
        assertEquals(listOf(ok to tomorrow), rows()) // 정상 하나만, 두 번 돌려도 한 번
        assertEquals(0L, db.sql("select count(*) from notice where todo_id in (?, ?, ?)").params(left, dTodo, eTodo).query(Long::class.java).single())
        // 마감일이 바뀌면 새 마감일에 한 번 더
        db.sql("update todo set due = ? where id = ?").params(today.plusDays(2), ok).update()
        notices.dueSoon(tomorrow); notices.dueSoon(tomorrow)
        assertEquals(listOf(ok to tomorrow, ok to today.plusDays(2)), rows())
    }

    @Test
    fun `푸시 구독은 허용된 푸시 서버 주소와 맞는 키만 받는다`() {
        val (vPub, vPriv) = WebPush.newKeyPair()
        val push = PushService(db, members, WebPush.b64(WebPush.raw(vPub)), WebPush.b64(vPriv.s.toByteArray().takeLast(32).toByteArray()), "mailto:a@b.test")
        val u = user("수진")
        val ua = WebPush.b64(WebPush.raw(WebPush.newKeyPair().first))
        val au = WebPush.b64(ByteArray(16))
        val count = { db.sql("select count(*) from push_subscription where user_id = ?").param(u).query(Long::class.java).single() }
        listOf(
            "https://127.0.0.1/x", "http://fcm.googleapis.com/x", "https://fcm.googleapis.com:8443/x",
            "https://fcm.googleapis.com/" + "a".repeat(1000), "https://updates.push.services.mozilla.com.evil.test/x",
        ).forEach { assertFailsWith<IllegalArgumentException>(it.take(50)) { push.subscribe(u, it, ua, au) } }
        assertFailsWith<IllegalArgumentException> { push.subscribe(u, "https://fcm.googleapis.com/fcm/send/k", "not-a-key", au) }
        assertFailsWith<IllegalArgumentException> { push.subscribe(u, "https://fcm.googleapis.com/fcm/send/k", ua, WebPush.b64(ByteArray(8))) }
        assertEquals(0L, count())
        push.subscribe(u, "https://fcm.googleapis.com/fcm/send/k", ua, au)
        push.subscribe(u, "https://updates.push.services.mozilla.com/wpush/v2/k", ua, au)
        assertEquals(2L, count())
        // R92: 탈퇴한 계정으로는 구독이 남지 않는다
        val gone = user("수진"); db.sql("update app_user set deleted_at = now() where id = ?").param(gone).update()
        assertFailsWith<IllegalStateException> { push.subscribe(gone, "https://fcm.googleapis.com/fcm/send/g", ua, au) }
        assertEquals(0L, db.sql("select count(*) from push_subscription where user_id = ?").param(gone).query(Long::class.java).single())
    }
}
