package kr.teamlog.ingest

import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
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
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@SpringBootTest
@Testcontainers
class IngestServiceTest {
    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val pg = PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
    }

    @Autowired lateinit var svc: IngestService
    @Autowired lateinit var members: MembershipService
    @Autowired lateinit var db: JdbcClient

    private val full = File("../fixtures/kakao/android_ko.txt").readText()
    private var minjae = 0L
    private var harin = 0L
    private var team = 0L

    private fun user(name: String) =
        db.sql("insert into app_user(email, display_name) values (?, ?) returning id").params("$name-${System.nanoTime()}@ex.test", name).query(Long::class.java).single()

    private fun bodies() = db.sql("select author_name, body from message where team_id = ? order by at, seq").param(team)
        .query { rs, _ -> rs.getString(1) to rs.getString(2) }.list()

    @BeforeEach
    fun setUp() {
        minjae = user("민재"); harin = user("하린")
        team = members.createTeam("t", minjae, "민재", java.time.LocalDate.now().plusMonths(4))
        members.requestJoin(team, harin, "하린")
        members.approve(team, minjae, members.pending(team, minjae).single().id, "하린")
    }

    @Test
    fun `대화는 동의 두 가지와 단톡 고지 6시간 뒤부터, 회의는 동의만`() {
        val up = { c: String? -> svc.consented(team, minjae, c, chat = true) { svc.uploadKakao(team, minjae, full) } }
        kotlin.test.assertFailsWith<IllegalArgumentException> { up(null) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { up("upload-old") }
        val notYet = kotlin.test.assertFailsWith<IllegalStateException> { up(UPLOAD_CONSENT) }
        assertEquals("먼저 단톡방에 팀로그를 알려 주세요", notYet.message)
        members.noticed(team, minjae)
        kotlin.test.assertTrue(kotlin.test.assertFailsWith<IllegalStateException> { up(UPLOAD_CONSENT) }.message!!.startsWith("단톡방에 알린 지 6시간 뒤("))
        kotlin.test.assertFailsWith<kr.teamlog.team.AccessDenied> { members.noticed(team, harin) } // 정리 담당만
        db.sql("update team set noticed_at = now() - interval '6 hours 1 minute' where id = ?").param(team).update()
        val r = up(UPLOAD_CONSENT)
        assertEquals(UPLOAD_CONSENT, db.sql("select consent from source where id = ?").param(r.sourceId).query(String::class.java).single())
        // 다시 복사해도 시각이 늦어지지 않는다
        members.noticed(team, minjae)
        kotlin.test.assertTrue(db.sql("select noticed_at < now() - interval '6 hours' from team where id = ?").param(team).query(Boolean::class.java).single())
        // 회의 기록은 단톡 고지와 상관없이 동의만
        db.sql("update team set noticed_at = null where id = ?").param(team).update()
        svc.consented(team, minjae, UPLOAD_CONSENT, chat = false) {
            svc.uploadMeeting(team, minjae, "참석자 1: 발표는 18일로 해요", java.time.LocalDateTime.now().minusHours(1), listOf("민재"), emptyList())
        }
    }

    @Test
    fun `같은 파일을 두 번 올리면 두 번째는 새 메시지가 없다고 멈추고 출처를 남기지 않는다`() {
        val first = svc.uploadKakao(team, minjae, full)
        assertEquals(7, first.added)
        val stop = assertFailsWith<UploadStop> { svc.uploadKakao(team, harin, full) }
        assertEquals("NO_NEW", stop.code)
        assertEquals(1L, db.sql("select count(*) from source where team_id = ?").param(team).query(Long::class.java).single()) // 무료 횟수 그대로
    }

    @Test
    fun `B3 빈 파일·영어 설정·형식 아님, B3d 다른 단톡방, B3c 빈틈은 확인을 받는다`() {
        assertEquals("EMPTY", assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, " \n") }.code)
        assertEquals("ENGLISH", assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, "Date Saved : 2026. 12. 9. 21:40\n\nDecember 9, 2026 at 9:40 PM, Minjae : hi\n") }.code)
        assertEquals("NOT_KAKAO", assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, "회의록 초안") }.code)
        svc.uploadKakao(team, minjae, "2026년 12월 9일 오후 9:40, 민재 : 발표는 18일\n2026년 12월 9일 오후 9:41, 하린 : 좋아요\n")
        val other = "2026년 12월 9일 오후 9:41, 가 : a\n2026년 12월 9일 오후 9:43, 나 : b\n2026년 12월 9일 오후 9:44, 다 : c\n"
        val o = assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, other) }
        assertEquals("OTHER_ROOM", o.code); assertEquals(3, o.extra["authors"]); assertEquals(0, o.extra["overlap"])
        // 지난번 이름(민재, 하린)의 딱 절반이 있으면 같은 방으로 본다
        assertEquals(3, svc.uploadKakao(team, minjae, "2026년 12월 9일 오후 9:40, 민재 : 새 말\n2026년 12월 9일 오후 9:40, 가 : x\n2026년 12월 9일 오후 9:41, 나 : y\n").added)
        assertEquals(3, svc.uploadKakao(team, minjae, other, otherOk = true).added)
        val later = "2026년 12월 11일 오전 8:12, 민재 : 다시\n"
        val g = assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, later) }
        assertEquals("GAP", g.code); assertEquals("2026-12-09T21:44", g.extra["from"]); assertEquals("2026-12-11T08:12", g.extra["to"])
        svc.uploadKakao(team, minjae, later, gapOk = true)
        assertEquals(listOf(mapOf<String, Any>("from" to "2026-12-09T21:44", "to" to "2026-12-11T08:12")), svc.gaps(team, minjae))
        svc.uploadKakao(team, minjae, "2026년 12월 10일 오전 9:00, 민재 : 빠졌던 말\n2026년 12월 11일 오전 8:12, 민재 : 다시\n")
        assertEquals(emptyList(), svc.gaps(team, minjae)) // 그 사이 대화가 들어오면 줄이 사라진다
        // 몇 명만 붙여넣은 뒤 전체를 올려도 다른 방으로 보지 않는다
        val many = (1..6).joinToString("") { "2026년 12월 11일 오전 8:12, 사람$it : 안녕\n" } + "2026년 12월 11일 오전 8:13, 민재 : 네\n2026년 12월 11일 오전 8:13, 하린 : 네\n2026년 12월 11일 오전 8:13, 가 : 네\n"
        svc.uploadKakao(team, minjae, many)
        // 긴 한 줄은 영어 판정이 바로 끝난다(되돌아가며 찾지 않는다)
        val t0 = System.nanoTime()
        assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, "PM, " + "a, ".repeat(3000)) }
        assert(System.nanoTime() - t0 < 2_000_000_000)
    }

    @Test
    fun `앞부분만 올린 뒤 전체를 올리면 새 메시지만 더한다`() {
        val head = full.lines().takeWhile { !it.contains("12월 9일") }.joinToString("\n")
        assertEquals(3, svc.uploadKakao(team, minjae, head).added)
        assertEquals(4, svc.uploadKakao(team, minjae, full).added)
        assert(svc.kakaoUntil(team, minjae)!!.matches(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}""")))
    }

    @Test
    fun `빼기한 사람의 본문은 지우고 다음 업로드에서도 저장하지 않는다`() {
        svc.uploadKakao(team, minjae, full)
        val before = svc.optOutPreview(team, harin)
        assertEquals(bodies().count { it.first == "하린" }.toLong(), before["messages"])
        assertEquals(false, before["done"])
        assertEquals(0L, before["soleDecisions"]) // 아직 결정이 없으면 0(쿼리가 돌아가는지)
        svc.optOut(team, harin)
        assertEquals(0L, svc.optOutPreview(team, harin)["messages"])
        assertEquals(true, svc.optOutPreview(team, harin)["done"])
        assertNull(bodies().single { it.first == "하린" }.second)
        val more = full + "2026년 12월 10일 오전 1:00, 하린 : 새 메시지\n"
        // 빼기한 사람 말만 새로 있으면 새 메시지가 없는 것(저장하지 않는다)
        assertEquals("NO_NEW", assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, more) }.code)
        assertEquals(listOf<String?>(null), bodies().filter { it.first == "하린" }.map { it.second })
    }

    @Test
    fun `같은 분 중간에서 시작하는 겹친 내보내기도 중복 없이 합친다`() {
        val a = "2026년 1월 1일 오전 10:00, 민재 : a\n2026년 1월 1일 오전 10:00, 민재 : b\n2026년 1월 1일 오전 10:00, 민재 : c\n"
        val b = "2026년 1월 1일 오전 10:00, 민재 : b\n2026년 1월 1일 오전 10:00, 민재 : c\n2026년 1월 1일 오전 10:01, 민재 : d\n"
        svc.uploadKakao(team, minjae, a)
        assertEquals(1, svc.uploadKakao(team, minjae, b).added)
    }

    @Test
    fun `빼기는 공백 바꾼 이름에도 걸리고 동시 업로드에도 새지 않는다`() {
        val many = (0 until 3000).joinToString("") { "2026년 1월 2일 오전 10:00, 하린 : m$it\n" }
        val t = Thread { svc.uploadKakao(team, minjae, many) }
        t.start(); Thread.sleep(200); svc.optOut(team, harin); t.join()
        assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, "2026년 1월 1일 오전 10:00, 하 린 : x\n") } // 빼기한 사람 말뿐이면 새 메시지 없음
        assertEquals(0L, db.sql("select count(*) from message where team_id = ? and body is not null and author_name like '하%'").param(team).query(Long::class.java).single())
    }

    @Test
    fun `승인 안 된 사람은 올릴 수 없다`() {
        val stranger = user("낯선")
        members.requestJoin(team, stranger, "낯선")
        assertFailsWith<AccessDenied> { svc.uploadKakao(team, stranger, full) }
    }

    @Test
    fun `빼기는 NBSP가 낀 이름으로 이미 저장된 본문도 지운다`() {
        svc.uploadKakao(team, minjae, "2026년 1월 3일 오전 10:00, 하\u00a0린 : y\n")

        svc.optOut(team, harin)
        assertEquals(0L, db.sql("select count(*) from message where team_id = ? and body is not null and author_name like '하%'").param(team).query(Long::class.java).single())
    }

    private val meetAt = java.time.LocalDateTime.of(2026, 12, 5, 14, 0)

    @Test
    fun `회의 받아쓰기 - 팀원 이름·외부 참석자·번호 이름과 경과 시간`() {
        val text = "민재 00:00\n중간점검은 도서관 세미나실 2\n\n김교수 01:30\n범위를 줄이세요\n\n참석자 3 02:00\n네"
        val r = svc.uploadMeeting(team, minjae, text, meetAt, listOf("민재", "하린"), listOf("김교수"))
        assertEquals(4, r.added)
        val rows = db.sql("select author_name, at, body from message where team_id = ? order by at, seq").param(team)
            .query { rs, _ -> Triple(rs.getString(1), rs.getTimestamp(2).toLocalDateTime().toLocalTime().toString(), rs.getString(3)) }.list()
        assertEquals(listOf("회의", "민재", "외부 참석자", "참석자 3"), rows.map { it.first })
        assertEquals("참석자: 민재, 하린, 외부 참석자 1명", rows[0].third)
        assertEquals(listOf("14:00", "14:00", "14:01", "14:02"), rows.map { it.second })
        assertFailsWith<UploadStop> { svc.uploadMeeting(team, harin, text, meetAt, listOf("민재", "하린"), listOf("김교수")) } // 같은 회의를 다시 올리면 새 메시지 없음
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, text, meetAt, listOf("모르는사람"), emptyList()) }
        // R68: 고쳐 다시 올려도 참석자 머리 줄은 하나, 본문은 새 참석자로. 빼기하면 머리 줄의 이름도 '팀원'으로
        assertEquals(1, svc.uploadMeeting(team, minjae, "$text\n\n민재 03:00\n끝", meetAt, listOf("민재"), listOf("김교수")).added)
        val heads = { db.sql("select body from message where team_id = ? and author_name = '회의' order by at").param(team).query(String::class.java).list() }
        assertEquals(listOf("참석자: 민재, 외부 참석자 1명"), heads())
        svc.uploadMeeting(team, minjae, "민재: 다음 회의", meetAt.plusDays(1), listOf("민재", "하린"), emptyList())
        svc.optOut(team, harin)
        assertEquals(listOf("참석자: 민재, 외부 참석자 1명", "참석자: 민재, 팀원"), heads())
    }

    @Test
    fun `빼기한 팀원이 참석했으면 이름 붙은 말은 빼고, 말한 사람을 모르는 받아쓰기는 받지 않는다`() {
        svc.optOut(team, harin)
        val named = svc.uploadMeeting(team, minjae, "하린: 제가 맡을게요\n민재: 좋아요", meetAt, listOf("민재", "하린"), emptyList())
        assertEquals(1, named.excluded)
        assertNull(bodies().single { it.first == "하린" }.second)
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, "참석자 1: 제가 맡을게요", meetAt, listOf("하린"), emptyList()) }
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, "요약: 하린이 맡기로", meetAt, listOf("하린"), emptyList()) }
    }

    @Test
    fun `R12 - 이름 변형 머리줄도 빼기, 참석자에서 빼도 모르는 말한 사람은 거절, 참석자 줄엔 수만`() {
        svc.optOut(team, harin)
        val r = svc.uploadMeeting(team, minjae, "민재 00:00\n안녕\n\n하린님 00:10\n비밀", meetAt, listOf("민재", "하린"), emptyList())
        assertEquals(1, r.excluded)
        assertEquals(listOf("회의" to "참석자: 민재, 팀원 1명", "민재" to "안녕", "하린" to null), bodies())
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, "민재 00:00\n안녕\n\n참석자 2 00:10\n비밀", meetAt, listOf("민재"), emptyList()) }
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, "민재 00:00\n안녕\n\n박멘토 00:10\n비밀", meetAt, listOf("민재"), emptyList()) }
    }

    @Test
    fun `R12 - 외부 참석자 이름은 본문에서도 지우고, 팀원과 겹치거나 경과가 24시간을 넘으면 거절`() {
        svc.uploadMeeting(team, minjae, "김교수 00:00\n범위를 줄이세요\n\n민재 00:30\n김교수님 말대로 할게요", meetAt, listOf("민재"), listOf("김교수"))
        assertEquals(listOf("외부 참석자" to "범위를 줄이세요", "민재" to "외부 참석자님 말대로 할게요"), bodies().drop(1))
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, "a", meetAt, listOf("민재"), listOf("하린")) }
        assertFailsWith<IllegalArgumentException> { svc.uploadMeeting(team, minjae, "민재 30:00:00\n늦은 말", meetAt, listOf("민재"), emptyList()) }
    }

    @Test
    fun `R13 - 나간 뒤에도 내 메시지 빼기를 할 수 있고, 삭제 예약 중엔 올리지 못한다`() {
        svc.uploadKakao(team, minjae, full)
        members.leave(team, harin)
        svc.optOut(team, harin)
        assert(bodies().filter { it.first == "하린" }.all { it.second == null })
        members.scheduleDeletion(team, minjae)
        assertEquals(true, members.deletionScheduledAt(team, minjae) != null)
        assertFailsWith<IllegalStateException> { svc.uploadKakao(team, minjae, full) }
        members.cancelDeletion(team, minjae)
        assertEquals("NO_NEW", assertFailsWith<UploadStop> { svc.uploadKakao(team, minjae, full) }.code) // 삭제 확인은 지나 중복까지 갔다
    }

    @Test
    fun `붙여넣기 - 날짜 없는 복사본은 고른 날짜로, 같은 대화를 PC 내보내기로 다시 올리면 중복`() {
        val copied = "[민재] [오후 3:12] 발표 18일로 하자\n[하린] [오후 3:13] 좋아요\n그날 봐요"
        val r = svc.uploadPaste(team, minjae, copied, java.time.LocalDate.of(2026, 12, 9))
        assertEquals(2, r.added)
        assertEquals(listOf("민재" to "발표 18일로 하자", "하린" to "좋아요\n그날 봐요"), bodies())
        val export = "--------------- 2026년 12월 9일 수요일 ---------------\n$copied"
        assertEquals("NO_NEW", assertFailsWith<UploadStop> { svc.uploadKakao(team, harin, export) }.code)
        assertEquals(0, svc.uploadPaste(team, minjae, full, java.time.LocalDate.of(2026, 1, 1)).duplicate) // 내보내기 전체도 그대로 받는다
        assertFailsWith<IllegalArgumentException> { svc.uploadPaste(team, minjae, "그냥 글", java.time.LocalDate.of(2026, 12, 9)) }
    }

    @Test
    fun `R176 - 모바일 내보내기 속 인용 한 줄로 복사본 처리하지 않는다`() {
        val text = "2026년 12월 3일 오후 3:05, 하린 : 공지 옮겨요\n[공지] [오후 3:00] 회의 취소\n2026년 12월 3일 오후 3:06, 민재 : 알겠어요"
        assertEquals(text, pasteAsExport(text, java.time.LocalDate.of(2026, 12, 3)))
    }

    @Test
    fun `R154 - PC 내보내기를 붙여 넣으면 고른 날짜가 아니라 파일의 날짜로`() {
        val export = "--------------- 2026년 12월 9일 수요일 ---------------\n[민재] [오후 3:12] 발표 18일로 하자\n[하린] [오후 3:13] 좋아요"
        svc.uploadPaste(team, minjae, export, java.time.LocalDate.of(2026, 12, 1))
        val at = db.sql("select at from message where team_id = ? order by at").param(team).query { rs, _ -> rs.getTimestamp(1).toLocalDateTime().toString() }.list()
        assertEquals(listOf("2026-12-09T15:12", "2026-12-09T15:13"), at)
    }

    @Test
    fun `R15 - 자정 넘김·중간 날짜 줄·본문 속 안드로이드 모양 줄·BOM`() {
        val d = java.time.LocalDate.of(2026, 12, 8)
        val copied = "\uFEFF[민재] [오후 11:58] 하나\n[하린] [오전 12:03] 둘\n2026년 12월 9일 수요일\n[민재] [오후 3:12] 셋\n2026년 12월 9일 오후 3:14, 철수 : 인용한 줄\n[하린] [오후 3:15] 넷"
        svc.uploadPaste(team, minjae, copied, d)
        val rows = db.sql("select body, at from message where team_id = ? order by at, seq").param(team)
            .query { rs, _ -> rs.getString(1) to rs.getTimestamp(2).toLocalDateTime().toString() }.list()
        assertEquals(listOf("하나" to "2026-12-08T23:58", "둘" to "2026-12-09T00:03", "셋\n 2026년 12월 9일 오후 3:14, 철수 : 인용한 줄" to "2026-12-09T15:12", "넷" to "2026-12-09T15:15"), rows)
        assertFailsWith<IllegalArgumentException> { svc.uploadPaste(team, minjae, copied, kr.teamlog.team.RetentionService.today().plusDays(1)) }
    }

    @Test
    fun `장부 기준 시각은 모든 기록에서 가장 늦은 대화`() {
        assertNull(svc.coveredUntil(team, minjae))
        svc.uploadKakao(team, minjae, full)
        val latest = svc.sources(team, minjae).mapNotNull { it.coveredUntil }.max()
        assertEquals(latest, svc.coveredUntil(team, minjae))
        assertFailsWith<AccessDenied> { svc.coveredUntil(team, user("남")) }
    }

    @Test
    fun `같은 채널은 한 팀에만, 연결과 풀기는 정리 담당만`() {
        val other = user("다른")
        val team2 = members.createTeam("t2", other, "다른", java.time.LocalDate.now().plusMonths(4))
        val ch = "C${System.nanoTime().toString().takeLast(10)}"
        svc.connectChannel(team, minjae, "SLACK", ch)
        svc.connectChannel(team, minjae, "SLACK", ch) // 같은 팀에 다시는 그대로
        assertEquals("다른 팀에 이미 연결된 채널이에요. 다른 채널을 골라 주세요", assertFailsWith<IllegalStateException> { svc.connectChannel(team2, other, "SLACK", ch) }.message)
        assertFailsWith<AccessDenied> { svc.connectChannel(team, harin, "SLACK", "C${System.nanoTime().toString().takeLast(10)}") }
        assertFailsWith<AccessDenied> { svc.disconnectChannel(team, harin, "SLACK", ch) }
        assertFailsWith<AccessDenied> { svc.channels(team, other) }
        assertEquals(listOf("SLACK" to ch), svc.channels(team, harin))
        svc.disconnectChannel(team, minjae, "SLACK", ch)
        svc.connectChannel(team2, other, "SLACK", ch) // 풀린 뒤에는 다른 팀이 잡을 수 있다
    }
}
