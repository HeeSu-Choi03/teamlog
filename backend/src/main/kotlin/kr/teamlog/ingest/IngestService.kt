package kr.teamlog.ingest

import kr.teamlog.team.requireOpen
import kr.teamlog.ledger.lockTeam
import kr.teamlog.parser.KakaoMessage
import kr.teamlog.parser.KakaoParser
import org.springframework.transaction.support.TransactionTemplate
import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/** 빼기 비교용 이름: 공백 빼고 소문자("하린 ", "하 린"도 같은 사람으로). 별칭("하린이")은 못 잡음 */
// NFKC(전각 영문·분해된 한글을 한 모양으로) 뒤 공백·제어·서식·결합 문자와 한글 채움 문자 등을 빼고 소문자로: 보이지 않는 글자로 빼기를 피하지 못하게
private val NAME_DROP = setOf(Character.CONTROL, Character.FORMAT, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.PRIVATE_USE).map { it.toInt() }.toSet() // 미지정(JDK보다 새 이모지 등)은 남긴다
private val NAME_BLANK = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)
data class SourceRow(val id: Long, val kind: String, val uploader: String?, val coveredUntil: String?, val uploadedAt: String, val messages: Long)

fun normName(s: String): String {
    // 소문자로 먼저 바꾼다: İ → i + 결합 점, 결합 점은 아래에서 빠진다
    val n = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase()
    val sb = StringBuilder()
    n.codePoints().filter { !Character.isWhitespace(it) && !Character.isSpaceChar(it) && Character.getType(it) !in NAME_DROP && it !in NAME_BLANK }
        .forEach { sb.appendCodePoint(it) }
    return sb.toString()
}

/** 회의 받아쓰기에서 이름을 읽었지만 팀원·외부 참석자 누구와도 맞지 않는 사람 */
const val UNKNOWN_SPEAKER = "알 수 없는 참석자"

private val COPIED_MSG = Regex("""^\[.+?] \[(오전|오후) (\d{1,2}):(\d{2})] .*""", RegexOption.DOT_MATCHES_ALL)
private val PC_DATE = Regex("""^-+ \d{4}년 \d{1,2}월 \d{1,2}일 .요일 -+$""")
private val COPIED_DATE = Regex("""^(\d{4})년 (\d{1,2})월 (\d{1,2})일 .요일$""")
// 복사본 본문 속에 다른 내보내기 모양 줄(인용 등)이 있으면 파서가 새 메시지로 읽는다: 앞에 공백을 붙여 본문으로 남긴다
private val EXPORT_LIKE = Regex("""^(\d{4}년 \d{1,2}월 \d{1,2}일 (오전|오후) |\d{4}\. \d{1,2}\. \d{1,2}\. (오전|오후) |-+ \d{4}년 ).*""", RegexOption.DOT_MATCHES_ALL)

/**
 * 붙여넣은 글을 카톡 내보내기 모양으로 바꾼다(파서는 TS와 같아야 하므로 건드리지 않고 입력을 맞춘다).
 * "[이름] [오후 3:12] 내용" 줄이 하나라도 있으면 복사본으로 본다: 고른 날짜의 PC 날짜 줄을 앞에 붙이고,
 * 중간의 "2026년 12월 9일 수요일" 줄은 PC 날짜 줄로 바꾸고, 시각이 거꾸로 가면(자정 넘김) 다음 날 줄을 넣는다.
 * 그런 줄이 없으면 내보내기 텍스트로 보고 그대로 둔다.
 */
private val MOBILE_MSG = Regex("""^\d{4}(?:년 |\. )\d{1,2}(?:월 |\. )\d{1,2}(?:일|\.) (?:오전|오후) \d{1,2}:\d{2}, .+ : """)

fun pasteAsExport(text: String, date: java.time.LocalDate): String {
    val lines = text.removePrefix("\uFEFF").split(Regex("\r\n|\n|\r"))
    // R154: PC 내보내기(대시 날짜 줄)는 [이름] [오후] 줄이 있어도 복사본이 아니다
    // R176: 모바일 내보내기 줄("2026년 12월 3일 오후 3:05, 이름 : 말")이 복사본 줄보다 많으면 내보내기다(본문 속 "[공지] [오후 3:00]" 인용 한 줄로 오판하지 않게).
    // 반대로 복사본 속 모바일 모양 인용 한 줄은 복사본 그대로(R15)
    val copied = lines.count { COPIED_MSG.matches(it) }
    if (copied == 0 || lines.any { PC_DATE.matches(it.trim()) } || lines.count { MOBILE_MSG.containsMatchIn(it) } >= copied) return text
    fun head(d: java.time.LocalDate) = "--------------- ${d.year}년 ${d.monthValue}월 ${d.dayOfMonth}일 ${"월화수목금토일"[d.dayOfWeek.value - 1]}요일 ---------------"
    var day = date
    var last = -1
    val out = mutableListOf(head(day))
    for (line in lines) {
        COPIED_DATE.matchEntire(line)?.let { m -> runCatching { java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull() }?.let { d -> // R116: 없는 날짜 줄은 본문으로
            day = d
            last = -1
            out += head(day)
        }?.let { continue }
        COPIED_MSG.matchEntire(line)?.let { m ->
            val h = m.groupValues[2].toInt() % 12 + if (m.groupValues[1] == "오후") 12 else 0
            val min = h * 60 + m.groupValues[3].toInt()
            if (min < last) { day = day.plusDays(1); out += head(day) }
            last = min
        }
        out += if (EXPORT_LIKE.matches(line)) " $line" else line
    }
    return out.joinToString("\n")
}

/** 올리기 화면이 보여 주는 두 가지 동의(단톡·참석자에게 알렸어요 / 해외 AI 처리) 문구 버전. 문구를 바꾸면 올린다 */
const val UPLOAD_CONSENT = "upload-2026-12"

/** 올리기를 멈추고 화면이 원인별 안내(B3·B3c·B3d·B3e)를 보이게 한다. 트랜잭션이 되돌려져 무료 횟수도 차감되지 않는다 */
class UploadStop(val code: String, message: String, val extra: Map<String, Any?> = emptyMap()) : RuntimeException(message)

// 되돌아가며 찾는 패턴(.*….*)은 긴 한 줄에서 시간이 폭발한다: 고정된 머리말과 짧은 범위만 본다
private val ENGLISH_EXPORT = Regex("""^(Date Saved|Talk_|-+ [A-Z][a-z]+day, )|\b[AP]M, [^:\n]{1,40} : """)

data class IngestResult(val sourceId: Long, val added: Int, val duplicate: Int, val excluded: Int, val skippedLines: Int, val coveredUntil: LocalDateTime?)

/**
 * 카톡 내보내기 업로드(기획안 3-3 증분 업로드):
 * - 같은 대화를 다시 올려도 메시지 키로 이미 있는 것은 건너뛴다
 * - "내 메시지 빼기"한 대화 속 이름의 메시지는 본문을 저장하지 않는다
 * - 승인된 팀원만 올릴 수 있다
 */
@Service
class IngestService(
    private val db: JdbcClient,
    private val members: MembershipService,
    private val tx: TransactionTemplate,
    private val retention: kr.teamlog.team.RetentionService,
    private val plans: kr.teamlog.team.PlanService,
) {

    @Transactional
    /**
     * 업로드 동의(기획안 R11·R12): 업로드마다 두 가지 동의를 받고 문구 버전을 소스에 남긴다.
     * 단톡 대화는 정리 담당이 단톡에 알린(A6) 지 6시간 뒤부터 받는다(이의 제기 시간). 회의 기록은 참석자에게 직접 알리므로 기다리지 않는다
     */
    fun consented(teamId: Long, userId: Long, consent: String?, chat: Boolean, upload: () -> IngestResult): IngestResult {
        requireConsent(teamId, userId, consent, chat)
        return upload().also { db.sql("update source set consent = ? where id = ?").params(UPLOAD_CONSENT, it.sourceId).update() }
    }

    /** 동의 확인만(메시지 하나 기록처럼 따로 트랜잭션을 여는 곳에서) */
    fun requireConsent(teamId: Long, userId: Long, consent: String?, chat: Boolean) {
        members.requireApproved(teamId, userId)
        require(consent == UPLOAD_CONSENT) { "단톡에 미리 알렸는지와 해외 AI로 보내는 데 동의하는지 모두 체크해 주세요" }
        if (chat) requireNoticed(teamId)
    }

    /** R130: 대화를 가져오는 모든 길(카톡·붙여넣기·슬랙·디스코드)은 단톡방에 알린 지 6시간 뒤부터 */
    fun requireNoticed(teamId: Long) {
        run {
            val (open, at) = db.sql("select noticed_at + interval '6 hours' <= now(), to_char((noticed_at + interval '6 hours') at time zone 'Asia/Seoul', 'FMMM\"월\" FMDD\"일\" HH24:MI') from team where id = ?")
                .param(teamId).query { rs, _ -> (rs.getObject(1) as Boolean?) to rs.getString(2) }.single()
            check(open != null) { "먼저 단톡방에 팀로그를 알려 주세요" }
            check(open) { "단톡방에 알린 지 6시간 뒤($at)부터 올릴 수 있어요" }
        }
    }

    @Transactional
    fun uploadKakao(teamId: Long, userId: Long, text: String, gapOk: Boolean = false, otherOk: Boolean = false): IngestResult {
        val me = members.requireApproved(teamId, userId)
        if (text.isBlank()) throw UploadStop("EMPTY", "빈 파일이에요")
        // R85: 화면의 10MB 제한을 서버도 지킨다(글자 수로, 한글 3바이트 기준 넉넉히)
        require(text.length <= 10 * 1024 * 1024) { "파일이 너무 커요. 10MB까지 올릴 수 있어요" }
        val parsed = KakaoParser.parse(text)
        if (parsed.messages.isEmpty()) {
            if (text.lineSequence().take(200).any { ENGLISH_EXPORT.containsMatchIn(it.take(300)) }) throw UploadStop("ENGLISH", "영어로 설정된 카톡에서 내보낸 파일이에요")
            throw UploadStop("NOT_KAKAO", "카톡 대화 형식을 읽지 못했어요")
        }
        // B3d 다른 단톡방: 파일 참여자 중 지난번까지 올린 단톡 대화에 나온 이름이 절반도 안 되면(첫 올리기는 비교할 것이 없어 넘어간다)
        if (!otherOk) {
            val known = db.sql(
                "select distinct m.author_name from message m join source s on s.id = m.source_id where m.team_id = ? and s.kind in ('KAKAO_FILE', 'PASTE')",
            ).param(teamId).query { rs, _ -> normName(rs.getString(1)) }.set() - ""
            val authors = parsed.messages.map { normName(it.author) }.toSet() - ""
            val overlap = authors.count { it in known }
            // 지난번 이름이 이번 파일에 절반 넘게 있으면 같은 방(붙여넣기로 몇 명만 먼저 올린 뒤 전체를 올리는 경우)
            if (known.isNotEmpty() && authors.size >= 2 && overlap * 2 < authors.size && overlap * 2 < known.size) {
                val name = db.sql("select name from team where id = ?").param(teamId).query(String::class.java).single()
                throw UploadStop("OTHER_ROOM", "다른 단톡방 대화 같아요", mapOf("authors" to authors.size, "overlap" to overlap, "team" to name))
            }
        }
        // B3c 빈틈: 지난번 카톡 대화의 마지막 시각보다 이번 파일의 첫 메시지가 뒤면 그 사이가 빠졌을 수 있다
        val last = db.sql("select max(m.at) from message m join source s on s.id = m.source_id where m.team_id = ? and s.kind in ('KAKAO_FILE', 'PASTE')")
            .param(teamId).query(LocalDateTime::class.java).optional().orElse(null)
        val first = parsed.messages.minOf { LocalDateTime.parse(it.at) }
        val gap = last != null && first > last
        if (gap && !gapOk) throw UploadStop("GAP", "지난번 대화와 이어지지 않아요", mapOf("from" to last.toString(), "to" to first.toString()))
        val r = insert(teamId, me.id, "KAKAO_FILE", parsed.messages).let { it.copy(skippedLines = it.skippedLines + parsed.skipped) }
        if (gap) db.sql("update source set gap_from = ?, gap_to = ? where id = ?").params(last, first, r.sourceId).update()
        return r
    }

    /** B3c 장부 맨 위 '빠진 기간' 줄 */
    fun gaps(teamId: Long, userId: Long): List<Map<String, Any>> {
        members.requireApproved(teamId, userId)
        // 나중에 그 사이 대화가 들어왔으면(다시 내보내 올림) 더 보이지 않는다
        return db.sql(
            """select gap_from, gap_to from source g where team_id = ? and gap_from is not null
                 and not exists (select 1 from message m join source s on s.id = m.source_id
                                 where m.team_id = g.team_id and s.kind in ('KAKAO_FILE', 'PASTE') and m.at > g.gap_from and m.at < g.gap_to)
               order by gap_from""",
        ).param(teamId)
            .query { rs, _ -> mapOf<String, Any>("from" to rs.getTimestamp(1).toLocalDateTime().toString(), "to" to rs.getTimestamp(2).toLocalDateTime().toString()) }.list()
    }

    /**
     * 대화 텍스트 붙여넣기(기획안 76줄: 파일 형식이 안 맞을 때도 열려 있는 길).
     * 내보내기 텍스트면 그대로, 카톡에서 여러 메시지를 복사한 "[이름] [오후 3:12] 내용"(날짜 없음)이면 고른 날짜의 PC 내보내기로 읽는다.
     * 키가 파일 올리기와 같아 나중에 같은 대화를 내보내기로 올려도 중복으로 들어가지 않는다.
     * ponytail: 작성자 없는 글 한 개(공유하기로 받은 본문)는 받지 않는다. 카톡 공유 시트 지원을 확인한 뒤(기획안 v1.5)
     */
    @Transactional
    fun uploadPaste(teamId: Long, userId: Long, text: String, date: java.time.LocalDate): IngestResult {
        val me = members.requireApproved(teamId, userId)
        require(text.length <= 300_000) { "붙여넣은 글이 너무 길어요. 파일로 올려 주세요" }
        require(!date.isAfter(kr.teamlog.team.RetentionService.today())) { "대화 날짜가 오늘 뒤예요" }
        val parsed = KakaoParser.parse(pasteAsExport(text, date))
        require(parsed.messages.isNotEmpty()) { "카톡 대화 형식을 읽지 못했어요. 카톡에서 메시지를 길게 눌러 복사해 주세요" }
        return insert(teamId, me.id, "PASTE", parsed.messages).let { it.copy(skippedLines = it.skippedLines + parsed.skipped) }
    }

    /**
     * 회의 받아쓰기·회의록 붙여넣기(기획안 3-4, C2). 파일(txt·srt·vtt)은 화면이 텍스트로 읽어 보낸다.
     * - 말한 사람: 팀원 대화 속 이름이면 그 이름(빼기가 그대로 적용), 외부 참석자 이름이면 "외부 참석자", "참석자 1" 같은 번호 이름은 그대로(정리 때 AI가 추정), 없으면 "회의"
     * - 시각: 회의 시작 + 받아쓰기의 경과 시간
     * - 맨 앞에 참석자 줄을 넣어 AI가 번호 이름을 추정할 수 있게 한다
     * ponytail: 같은 회의를 고쳐서 다시 올리면 중복으로 들어간다. 회의 단위로 바꿔 넣기가 필요하면 source에 회의 키를 두기
     */
    @Transactional
    fun uploadMeeting(teamId: Long, userId: Long, text: String, startedAt: LocalDateTime, attendees: List<String>, externals: List<String>): IngestResult {
        db.lockTeam(teamId) // 빼기 목록·팀원 이름을 읽기 전에(그사이 빼기한 사람 이름이 참석자 줄에 남지 않게)
        val me = members.requireApproved(teamId, userId)
        require(text.isNotBlank()) { "회의 내용이 비어 있어요" }
        require(text.length <= 300_000) { "회의 기록이 너무 길어요. 나눠서 올려 주세요" }
        require(!isFuture(startedAt)) { "회의 날짜가 미래예요" }
        // R70: 이름 목록이 길면 본문을 이름마다 훑어 CPU를 오래 잡는다
        require(attendees.size + externals.size <= 50 && (attendees + externals).all { it.length <= 50 }) { "참석자는 50명, 이름은 50자까지 적어 주세요" }
        val team = db.sql("select chat_name from team_member where team_id = ? and status = 'APPROVED' and chat_name is not null").param(teamId)
            .query { rs, _ -> rs.getString(1) }.list().associateBy { normName(it) } - ""
        val outside = externals.map { normName(it) }.filter { it.isNotEmpty() }.toSet()
        require(outside.none { it in team }) { "외부 참석자 이름이 팀원 이름과 같아요. 구분되게 적어 주세요" }
        val present = attendees.map { team[normName(it)] ?: throw IllegalArgumentException("팀원이 아닌 참석자예요: $it") }.distinct()
        fun known(label: String) = normName(label).let { it in team || it in outside } || MeetingText.GENERIC.matches(label)
        // 모르는 이름의 머리줄("하린님 00:10", "하린(PM) 00:10")은 앞부분이 팀원 이름이면 그 팀원으로(가장 긴 것): 빼기가 그대로 먹게
        fun prefixMember(label: String) = normName(label).let { n -> team.keys.filter { n.startsWith(it) }.maxByOrNull { it.length } }?.let { team.getValue(it) }
        fun author(t: MeetingText.Turn): String {
            val sp = t.speaker ?: return "회의"
            if (t.unsure) return prefixMember(sp) ?: UNKNOWN_SPEAKER
            return team[normName(sp)] ?: if (normName(sp) in outside) "외부 참석자" else sp
        }
        val turns = MeetingText.turns(text, ::known)
        require(turns.isNotEmpty()) { "회의 내용이 비어 있어요" }
        require(turns.all { it.offsetSec <= 86_400 }) { "받아쓰기 경과 시간이 24시간을 넘어요. 시간 표기를 확인해 주세요" }
        val start = startedAt.withSecond(0).withNano(0)
        require(!isFuture(start.plusSeconds(turns.maxOf { it.offsetSec }))) { "회의 끝 시각이 미래예요. 회의 날짜를 확인해 주세요" }
        val authors = turns.map { author(it) }

        // 빼기한 팀원이 팀에 있으면(참석자 목록과 상관없이: 목록은 올리는 사람이 고른 것) 말한 사람을 모르는 덩어리를 받지 않는다
        val optedOut = db.sql("select chat_name from opt_out where team_id = ?").param(teamId).query { rs, _ -> normName(rs.getString(1)) }.set()
        require(optedOut.isEmpty() || authors.none { it == "회의" || it == UNKNOWN_SPEAKER || MeetingText.GENERIC.matches(it) }) {
            "'내 메시지 빼기'를 한 팀원이 있는 팀이에요. 말한 사람 이름이 모두 붙은 받아쓰기만 올릴 수 있어요"
        }

        // 참석자 줄: 빼기한 팀원은 이름 대신 수만, 외부 참석자도 수만
        val (hidden, shown) = present.partition { normName(it) in optedOut }
        val head = "참석자: " + (shown + listOfNotNull(
            hidden.size.takeIf { it > 0 }?.let { "팀원 ${it}명" },
            outside.size.takeIf { it > 0 }?.let { "외부 참석자 ${it}명" },
        )).joinToString(", ").ifEmpty { "적지 않음" }
        // 외부 참석자 이름은 본문에서도 지운다(기획안: 비멤버는 이름 대신 "외부 참석자")
        val rawOutside = externals.map { it.trim() }.filter { it.length >= 2 }.sortedByDescending { it.length }
        fun scrub(s: String) = rawOutside.fold(s) { acc, n -> acc.replace(n, "외부 참석자") }
        val rows = listOf("회의" to MeetingText.Turn(null, 0, head)) + authors.zip(turns)
        val seqs = mutableMapOf<LocalDateTime, Int>()
        val seen = mutableMapOf<String, Int>()
        val msgs = rows.map { (a, t) ->
            val at = start.plusSeconds(t.offsetSec).withSecond(0)
            val body = scrub(t.text)
            // 키는 덩어리 번호 대신 (시각, 사람, 본문, 같은 것 중 몇 번째): 중간에 덩어리가 늘어도 뒤가 모두 새 키가 되지 않게
            // R68: 참석자 머리 줄은 회의마다 하나(참석자·빼기 인원이 바뀌어도 같은 키, 본문은 아래에서 새것으로)
            val base = if (t === rows.first().second) "meeting\u0001$start\u0001head" else "meeting\u0001$start\u0001${t.offsetSec}\u0001$a\u0001$body"
            val n = seen.merge(base, 1, Int::plus)!!
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest("$base\u0001$n".toByteArray(Charsets.UTF_8))
            KakaoMessage(a, at.toString().take(16), seqs.merge(at, 1, Int::plus)!! - 1, body, java.util.HexFormat.of().formatHex(digest).take(16))
        }
        val r = insert(teamId, me.id, "MEETING", msgs, synthetic = setOf(msgs.first().key)) // 참석자 머리 줄은 새 메시지로 세지 않는다
        db.sql("update message set body = ? where team_id = ? and msg_key = ? and body is not null").params(msgs.first().body, teamId, msgs.first().key).update()
        return r
    }

    /**
     * 정리 담당이 슬랙·디스코드 채널을 팀에 연결한다. 가져오기는 연결된 채널만 된다.
     * ponytail: 봇이 들어간 채널이면 어느 팀 담당이든 연결할 수 있다. 팀마다 슬랙 앱을 설치(OAuth)하게 되면 그 설치의 채널만 받기
     */
    @Transactional
    fun connectChannel(teamId: Long, organizerUserId: Long, kind: String, channel: String) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, organizerUserId) // 팀원이 아니면 끝난 팀인지도 알 수 없게 먼저
        db.requireOpen(teamId)
        val table = when (kind) { "SLACK" -> "slack_channel"; "DISCORD" -> "discord_channel"; else -> throw IllegalArgumentException("슬랙이나 디스코드 채널을 골라 주세요") }
        // 같은 채널이 다른 글자로 두 번 연결되지 않게 형식을 좁힌다(디스코드: 앞 0 없는 숫자, 슬랙: 대문자 C·G·D로 시작)
        val ok = if (kind == "DISCORD") channel.matches(Regex("""[1-9]\d{16,19}""")) else channel.matches(Regex("""[CGD][A-Z0-9]{8,}"""))
        require(ok) { "채널 ID를 확인해 주세요(슬랙은 C로 시작하고, 디스코드는 숫자예요)" }
        // 다른 팀이 같은 채널을 잡으면 유일 인덱스(V32)가 막는다(두 팀이 동시에 연결해도)
        try {
            db.sql("insert into $table(team_id, channel_id) values (?, ?) on conflict (team_id, channel_id) do nothing").params(teamId, channel).update()
        } catch (e: org.springframework.dao.DuplicateKeyException) { throw IllegalStateException("다른 팀에 이미 연결된 채널이에요. 다른 채널을 골라 주세요") }
    }

    /**
     * 채널 연결 해제(정리 담당). 이후 가져오기는 안 되고, 이미 가져온 대화는 남는다.
     * 가져온 위치도 함께 지운다: 다시 연결하면 채널 처음부터 가져오지만 메시지 키가 같아 중복으로 들어가지 않는다
     */
    @Transactional
    fun disconnectChannel(teamId: Long, organizerUserId: Long, kind: String, channel: String) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, organizerUserId)
        val table = when (kind) { "SLACK" -> "slack_channel"; "DISCORD" -> "discord_channel"; else -> throw IllegalArgumentException("슬랙이나 디스코드 채널을 골라 주세요") }
        val n = db.sql("delete from $table where team_id = ? and channel_id = ?").params(teamId, channel).update()
        require(n == 1) { "연결된 채널이 아니에요" }
    }

    /** 연결된 채널 목록(승인된 팀원): 종류와 채널 ID */
    fun channels(teamId: Long, userId: Long): List<Pair<String, String>> {
        members.requireApproved(teamId, userId)
        return db.sql("select 'SLACK', channel_id from slack_channel where team_id = :t union all select 'DISCORD', channel_id from discord_channel where team_id = :t order by 1, 2")
            .param("t", teamId).query { rs, _ -> rs.getString(1) to rs.getString(2) }.list()
    }

    /**
     * 새 대화를 넣을 수 있는 팀인지. 삭제 예약 중(지울 데이터가 늘고 정리 때 AI로 나가지 않게, 취소하면 다시 됨)이거나
     * 보관 기간이 지난 팀(넣어도 바로 지워질 원문)은 막는다. 슬랙·디스코드는 가져오기 전에도 본다(채널 전체를 받은 뒤에야 막히지 않게)
     */
    private fun requireWritable(teamId: Long) {
        db.requireOpen(teamId)
        val scheduled = db.sql("select deletion_scheduled_at is not null from team where id = ?").param(teamId).query(Boolean::class.java).single()
        check(!scheduled) { "삭제가 예약된 팀이에요. 예약을 취소한 뒤 올려 주세요" }
        check(!retention.rawExpired(teamId)) { "보관 기간이 지나 원문을 지운 팀이라 더 올릴 수 없어요. 새 팀을 만들어 올려 주세요" }
    }

    /** 채널을 연결한 시각(연결이 없으면 null): 가져오기 앞뒤로 같아야 같은 연결이다 */
    private fun connectedAt(table: String, teamId: Long, channel: String) =
        db.sql("select connected_at from $table where team_id = ? and channel_id = ?").params(teamId, channel)
            .query { rs, _ -> rs.getObject(1, java.time.OffsetDateTime::class.java) }.list().firstOrNull()

    private fun requireConnected(table: String, teamId: Long, channel: String) {
        val n = db.sql("select count(*) from $table where team_id = ? and channel_id = ?").params(teamId, channel).query(Long::class.java).single()
        if (n == 0L) throw AccessDenied("팀에 연결된 채널이 아니에요")
    }

    /**
     * 슬랙 채널에서 지난번 이후 메시지를 가져온다(기획안: 슬랙은 자동 가져오기).
     * 슬랙 호출은 트랜잭션 밖에서, 저장과 "어디까지 가져왔는지" 갱신은 한 트랜잭션에서.
     */
    fun syncSlack(teamId: Long, userId: Long, channel: String, api: SlackApi): IngestResult? {
        val me = members.requireApproved(teamId, userId)
        requireConnected("slack_channel", teamId, channel)
        requireWritable(teamId)
        val since = connectedAt("slack_channel", teamId, channel)
        val oldest = db.sql("select last_ts from slack_channel where team_id = ? and channel_id = ?").params(teamId, channel)
            .query { rs, _ -> rs.getString(1) }.list().firstOrNull()
        val f = SlackFetch.history(api, channel, oldest)
        val newest = f.newest ?: return null
        return tx.execute {
            db.lockTeam(teamId)
            // 가져오는 사이 해제됐거나 해제 뒤 다시 연결됐으면(새 연결은 처음부터) 넣지도 위치를 쓰지도 않는다
            if (connectedAt("slack_channel", teamId, channel) != since) throw AccessDenied("가져오는 사이 채널 연결이 바뀌었어요. 다시 가져와 주세요")
            // 입장 알림만 있던 구간도 다시 가져오지 않도록 걸러진 것까지 포함한 가장 새 ts로(슬랙 ts는 정수 10자리.소수 6자리라 숫자로 비교)
            db.sql("update slack_channel set last_ts = ? where team_id = ? and channel_id = ? and (last_ts is null or last_ts::numeric < ?::numeric)")
                .params(newest, teamId, channel, newest).update()
            when {
                f.messages.isNotEmpty() -> insert(teamId, me.id, "SLACK", f.messages, f.aliases).let { it.copy(skippedLines = it.skippedLines + f.skipped) }
                f.skipped > 0 -> IngestResult(0, 0, 0, 0, f.skipped, null) // 넣은 글은 없지만 건너뛴 글이 있음(sourceId 0 = 출처 없음)
                else -> null
            }
        }
    }

    /** 디스코드 채널에서 지난번 이후 메시지를 가져온다(슬랙과 같은 흐름, 위치는 메시지 id) */
    fun syncDiscord(teamId: Long, userId: Long, channel: String, api: DiscordApi): IngestResult? {
        val me = members.requireApproved(teamId, userId)
        requireConnected("discord_channel", teamId, channel)
        requireWritable(teamId)
        val since = connectedAt("discord_channel", teamId, channel)
        val after = db.sql("select last_id from discord_channel where team_id = ? and channel_id = ?").params(teamId, channel)
            .query { rs, _ -> rs.getObject(1) as Long? }.list().firstOrNull()
        // 권한이 없으면 본문이 빈 채로 와 그 구간을 잃는다: 가져오기 전에 확인하고 멈춘다
        check(api.canReadContent()) { "디스코드 봇에 '메시지 내용' 권한을 켜 주세요" }
        val f = DiscordFetch.history(api, channel, after)
        val newest = f.newest ?: return null
        return tx.execute {
            db.lockTeam(teamId)
            // 가져오는 사이 해제됐거나 해제 뒤 다시 연결됐으면(새 연결은 처음부터) 넣지도 위치를 쓰지도 않는다
            if (connectedAt("discord_channel", teamId, channel) != since) throw AccessDenied("가져오는 사이 채널 연결이 바뀌었어요. 다시 가져와 주세요")
            db.sql("update discord_channel set last_id = greatest(coalesce(last_id, 0), ?) where team_id = ? and channel_id = ?")
                .params(newest, teamId, channel).update()
            when {
                f.messages.isNotEmpty() -> insert(teamId, me.id, "DISCORD", f.messages, f.aliases).let { it.copy(skippedLines = it.skippedLines + f.skipped) }
                f.skipped > 0 -> IngestResult(0, 0, 0, 0, f.skipped, null)
                else -> null
            }
        }
    }

    /** 메시지를 넣는다. 호출하는 쪽이 트랜잭션을 연다. aliases: 메시지 키별 작성자의 다른 이름들 */
    private fun insert(teamId: Long, memberId: Long, kind: String, all: List<KakaoMessage>, aliases: Map<String, List<String>> = emptyMap(), synthetic: Set<String> = emptySet()): IngestResult {
        // 내일보다 뒤 시각은 기기 시계·파싱 오류: 넣으면 결정의 기준 시각이 미래로 올라가 이후 정리가 값을 못 바꾼다
        val ms = all.filter { !isFuture(LocalDateTime.parse(it.at)) }
        require(ms.isNotEmpty()) { "메시지 시각이 모두 미래예요. 기기 시간을 확인해 주세요" }
        db.lockTeam(teamId) // 빼기와 동시에 돌 때 빼기가 새지 않게
        check(db.sql("select count(*) from team_member where id = ? and team_id = ? and status = 'APPROVED'").params(memberId, teamId).query(Long::class.java).single() == 1L) { "팀에서 나가 올릴 수 없어요" } // R65: 잠금을 기다리는 사이 내보내졌으면
        requireWritable(teamId)
        val optedOut = db.sql("select chat_name from opt_out where team_id = ?").param(teamId).query { rs, _ -> normName(rs.getString(1)) }.set() - "" // 빈 이름은 아무와도 맞추지 않는다
        val coveredUntil = ms.maxOf { LocalDateTime.parse(it.at) }
        val sourceId = db.sql("insert into source(team_id, kind, uploaded_by, covered_until) values (?, ?, ?, ?) returning id")
            // 대화 시각은 한국 벽시계라 오프셋을 붙여 넣는다(시간대 없는 값이면 서버 시간대로 읽혀 UTC 서버에서 9시간 밀린다)
            .params(teamId, kind, memberId, coveredUntil.atZone(java.time.ZoneId.of("Asia/Seoul")).toOffsetDateTime()).query(Long::class.java).single()

        // 한 문장으로 모두 넣는다(한 줄씩이면 5000개에 12초). 이미 있는 키는 건너뛰고, 들어간 행만 돌려받는다
        // 빼기 비교는 작성자 이름과 다른 이름들(슬랙 표시 이름·실명·사용자 이름 등) 중 하나라도 맞으면
        val out = ms.map { m -> (listOf(m.author) + aliases[m.key].orEmpty()).any { normName(it) in optedOut } }
        // NUL은 DB가 받지 않아 가져오기가 같은 곳에서 계속 멈춘다: 공백으로
        fun noNul(s: String) = s.replace(Char(0), ' ')
        val sep = "\u0001"
        val inserted = db.sql(
            """insert into message(team_id, source_id, msg_key, author_name, at, seq, body, excluded, author_aliases)
               select ?, ?, k, a, t, s, b, e, case when al is null then null else string_to_array(al, chr(1)) end
               from unnest(?::text[], ?::text[], ?::timestamp[], ?::int[], ?::text[], ?::bool[], ?::text[]) as u(k, a, t, s, b, e, al)
               on conflict (team_id, msg_key) do nothing
               returning excluded, msg_key""",
        ).params(
            listOf<Any?>(
                teamId, sourceId,
                ms.map { it.key }.toTypedArray(),
                ms.map { noNul(it.author) }.toTypedArray(),
                ms.map { it.at }.toTypedArray(),
                ms.map { it.seq }.toTypedArray(),
                ms.mapIndexed { i, m -> if (out[i]) null else noNul(m.body) }.toTypedArray(),
                out.toTypedArray(),
                // 빼기한 사람의 다른 이름(실명 등)은 남기지 않는다
                ms.mapIndexed { i, m -> if (out[i]) null else aliases[m.key]?.joinToString(sep) { noNul(it) } }.toTypedArray(),
            ),
        ).query { rs, _ -> rs.getBoolean(1) to rs.getString(2) }.list()
        val added = inserted.size
        // B3e: 사람이 올린 파일에 새 메시지(빼기한 사람 것 말고)가 하나도 없으면 되돌린다(출처가 남지 않아 무료 횟수도 그대로)
        if (inserted.none { (out, key) -> !out && key !in synthetic } && kind in setOf("KAKAO_FILE", "PASTE", "MEETING")) {
            // 이번에 넣었다 되돌릴 메시지는 빼고, 카톡 파일과 붙여넣기는 같은 대화라 함께 본다
            val kinds = if (kind == "MEETING") arrayOf("MEETING") else arrayOf("KAKAO_FILE", "PASTE")
            val until = db.sql("select max(m.at) from message m join source s on s.id = m.source_id where m.team_id = ? and s.kind = any(?) and m.source_id <> ?")
                .params(teamId, kinds, sourceId).query(LocalDateTime::class.java).optional().orElse(null)
            throw UploadStop("NO_NEW", "새 메시지가 없어요", mapOf("until" to (until ?: coveredUntil).toString()))
        }
        if (kind != "NOTE") plans.requireCanUpload(teamId, pending = 1) // 새 메시지가 있을 때만 센다(넣은 것은 실패하면 되돌려진다). 메시지 하나 기록은 안 센다
        return IngestResult(sourceId, added, ms.size - added, inserted.count { it.first }, all.size - ms.size, coveredUntil)
    }

    private fun accounts(teamId: Long, memberId: Long) =
        db.sql("select provider || ':' || ext_id from member_account where team_id = ? and member_id = ?").params(teamId, memberId).query(String::class.java).list().filterNotNull()

    /** 그 ID의 글을 앞으로 빼고(opt_out에 ID를 이름처럼 넣는다) 이미 저장된 본문도 지운다 */
    private fun excludeAccount(teamId: Long, account: String) {
        db.sql("insert into opt_out(team_id, chat_name) values (?, ?) on conflict do nothing").params(teamId, account).update()
        db.sql("update message set body = null, excluded = true, author_aliases = null where team_id = ? and author_aliases @> array[?]::text[]").params(teamId, account).update()
    }

    /** 슬랙·디스코드에서 가져온 작성자 중 아직 아무 팀원과도 연결 안 된 사람: ID와 가장 최근 이름 */
    fun unlinkedAccounts(teamId: Long, userId: Long): List<Pair<String, String>> {
        members.requireApproved(teamId, userId)
        return db.sql("""select distinct on (a) a, author_name from message m, unnest(m.author_aliases) a
                         where m.team_id = ? and (a like 'slack:%' or a like 'discord:%')
                           and not exists (select 1 from member_account x where x.team_id = m.team_id and x.provider || ':' || x.ext_id = a)
                         order by a, m.at desc""").param(teamId).query { rs, _ -> rs.getString(1) to rs.getString(2) }.list()
    }

    /** R177: 연결된 슬랙·디스코드 계정과 누구에게 연결됐는지(잘못 연결하면 드러나고 정리 담당이 풀 수 있게) */
    fun linkedAccounts(teamId: Long, userId: Long): List<Map<String, Any?>> {
        members.requireApproved(teamId, userId)
        return db.sql("""select x.provider || ':' || x.ext_id, coalesce(tm.chat_name, tm.written_name),
                                (select m.author_name from message m where m.team_id = x.team_id and m.author_aliases @> array[x.provider || ':' || x.ext_id] order by m.at desc limit 1)
                         from member_account x join team_member tm on tm.id = x.member_id where x.team_id = ? order by 2, 1""").param(teamId)
            .query { rs, _ -> mapOf("account" to rs.getString(1), "member" to rs.getString(2), "name" to (rs.getString(3) ?: rs.getString(1))) }.list()
    }

    /**
     * "이건 나예요": 팀원이 자기 슬랙·디스코드 ID를 연결한다. 한 ID는 팀 안에서 한 사람에게만.
     * ponytail: 본인 확인 없이 자기 신고로 연결(목록이 팀원 모두에게 보여 잘못 연결하면 드러남). 슬랙 로그인으로 확인은 앱 설치 뒤
     */
    @Transactional
    fun linkAccount(teamId: Long, userId: Long, account: String, memberId: Long? = null) {
        db.lockTeam(teamId)
        val actor = members.requireApproved(teamId, userId)
        // 남의 ID를 자기 것으로 연결해 빼기로 지우지 못하게: 본인 연결은 그 계정의 이름 중 하나가 내 대화 속 이름과 같을 때만.
        // 다르면(이름을 바꾼 경우 등) 정리 담당이 팀원을 골라 연결한다
        val me = if (memberId == null || memberId == actor.id) actor else {
            members.requireOrganizer(teamId, userId)
            members.requireFormerOrCurrentMember(teamId, memberId)
        }
        val (provider, ext) = account.split(":", limit = 2).takeIf { it.size == 2 && it[0] in setOf("slack", "discord") && it[1].isNotBlank() }
            ?: throw IllegalArgumentException("연결할 계정을 골라 주세요")
        val seen = db.sql("select exists(select 1 from message where team_id = ? and author_aliases @> array[?]::text[])").params(teamId, account).query(Boolean::class.java).single()
        require(seen) { "이 팀 대화에 없는 계정이에요" }
        if (memberId == null || memberId == actor.id) {
            val names = db.sql("select distinct a from message m, unnest(m.author_aliases) a where m.team_id = ? and m.author_aliases @> array[?]::text[]")
                .params(teamId, account).query(String::class.java).list().filterNotNull() +
                db.sql("select distinct author_name from message where team_id = ? and author_aliases @> array[?]::text[]").params(teamId, account).query(String::class.java).list().filterNotNull()
            val mine = me.chatName?.let { normName(it) }
            check(actor.role == "ORGANIZER" || (mine != null && names.any { normName(it) == mine })) { "대화 속 이름이 달라 직접 연결할 수 없어요. 정리 담당에게 연결을 부탁해 주세요" }
        }
        val owner = db.sql("select member_id from member_account where team_id = ? and provider = ? and ext_id = ?").params(teamId, provider, ext).query(Long::class.java).list().firstOrNull()
        check(owner == null || owner == me.id) { "다른 팀원이 이미 연결한 계정이에요" }
        db.sql("insert into member_account(team_id, member_id, provider, ext_id) values (?, ?, ?, ?) on conflict do nothing").params(teamId, me.id, provider, ext).update()
        // 이미 빼기를 했으면 새로 연결한 ID의 글도 뺀다
        val optedOut = me.chatName != null && db.sql("select exists(select 1 from opt_out where team_id = ? and chat_name = ?)").params(teamId, me.chatName).query(Boolean::class.java).single()
        if (optedOut) excludeAccount(teamId, account)
    }

    /** 정리 담당이 잘못된 연결을 푼다. R93: 그 ID의 빼기는 그대로 둔다(본인 동의 없이 앞으로의 글이 다시 들어오지 않게) */
    @Transactional
    fun unlinkAccount(teamId: Long, organizer: Long, account: String) {
        db.lockTeam(teamId)
        members.requireOrganizer(teamId, organizer)
        val (provider, ext) = account.split(":", limit = 2).takeIf { it.size == 2 } ?: throw IllegalArgumentException("연결을 골라 주세요")
        val n = db.sql("delete from member_account where team_id = ? and provider = ? and ext_id = ?").params(teamId, provider, ext).update()
        require(n == 1) { "연결되지 않은 계정이에요" }
    }

    /** 본인 대화 속 이름의 메시지를 지금부터 계속 빼고, 이미 저장된 본문도 지운다(슬랙·디스코드의 다른 이름으로 저장된 것까지) */
    /**
     * B18 메시지 하나를 근거로 남긴다(지금 시각, 말한 사람은 화면이 적은 대화 속 이름). 넣은 메시지 키를 돌려준다.
     * 빼기를 요청한 사람의 말이면 거절한다(결정 근거로 쓸 수 없으니)
     */
    @Transactional
    fun note(teamId: Long, userId: Long, author: String, text: String, at: LocalDateTime? = null, consent: String? = null): String {
        db.lockTeam(teamId) // 하루 20개 세기와 넣기 사이에 같은 사람이 동시에 넣지 못하게. R89: 권한은 잠근 뒤에
        val me = members.requireApproved(teamId, userId)
        val a = author.trim().ifEmpty { me.chatName ?: me.writtenName }
        // 말한 사람은 지금 승인된 팀원 이름 중에서만(다른 사람 말처럼 꾸미지 못하게)
        val names = db.sql("select coalesce(chat_name, written_name) from team_member where team_id = ? and status = 'APPROVED'").param(teamId).query(String::class.java).list().filterNotNull()
        require(names.any { normName(it) == normName(a) }) { "말한 사람은 팀원 이름 중에서 골라 주세요" }
        val today = db.sql("select count(*) from source where team_id = ? and uploaded_by = ? and kind = 'NOTE' and created_at > now() - interval '1 day'")
            .params(teamId, me.id).query(Long::class.java).single()
        check(today < 20) { "메시지 기록은 하루 20개까지예요. 많으면 대화를 올려 주세요" }
        val body = text.trim()
        require(body.length in 1..2000) { "메시지는 1~2000자로 붙여 넣어 주세요" }
        require(a.length <= 50) { "이름이 너무 길어요" }
        val key = "note-" + java.util.UUID.randomUUID()
        val now = LocalDateTime.now(kr.teamlog.team.RetentionService.ZONE).withSecond(0).withNano(0)
        val at = (at ?: now).withSecond(0).withNano(0)
        require(!at.isAfter(now)) { "메시지 시각이 지금보다 뒤예요" }
        val r = insert(teamId, me.id, "NOTE", listOf(KakaoMessage(a, at.toString().take(16), 0, body, key)))
        if (consent != null) db.sql("update source set consent = ? where id = ?").params(consent, r.sourceId).update()
        check(r.excluded == 0) { "메시지 빼기를 요청한 사람의 말은 기록할 수 없어요" }
        return key
    }

    /** D11: 카톡으로 올린 대화가 어디까지인지(KST, 없으면 null). 최근 50개 목록에 기대지 않는다 */
    fun kakaoUntil(teamId: Long, userId: Long): String? {
        members.requireApproved(teamId, userId)
        // 올린 대화 기준(메시지를 빼도 줄지 않게). covered_until은 KST 오프셋을 붙여 넣어 서버 시간대와 상관없다
        return db.sql("select to_char(max(covered_until) at time zone 'Asia/Seoul', 'YYYY-MM-DD\"T\"HH24:MI') from source where team_id = ? and kind in ('KAKAO_FILE', 'PASTE')")
            .param(teamId).query(String::class.java).list().firstOrNull()
    }

    /** C1 올린 기록: 최근 50개. 올린 사람은 지금 승인된 팀원일 때만 이름을 보인다 */
    /** 장부 기준 시각: 팀의 모든 기록 중 가장 늦은 대화(최근 50개 목록과 따로) */
    fun coveredUntil(teamId: Long, userId: Long): String? {
        members.requireApproved(teamId, userId)
        return db.sql("select to_char(max(covered_until) at time zone 'Asia/Seoul', 'YYYY-MM-DD\"T\"HH24:MI') from source where team_id = ?")
            .param(teamId).query(String::class.java).list().firstOrNull()
    }

    fun sources(teamId: Long, userId: Long): List<SourceRow> {
        members.requireApproved(teamId, userId)
        return db.sql(
            """select s.id, s.kind, case when m.status = 'APPROVED' then coalesce(m.chat_name, m.written_name) end,
                      to_char(s.covered_until at time zone 'Asia/Seoul', 'YYYY-MM-DD"T"HH24:MI'), to_char(s.created_at at time zone 'Asia/Seoul', 'YYYY-MM-DD"T"HH24:MI'),
                      (select count(*) from message x where x.source_id = s.id and not x.excluded)
               from source s left join team_member m on m.id = s.uploaded_by
               where s.team_id = ? order by s.created_at desc, s.id desc limit 50""",
        ).param(teamId).query { rs, _ -> SourceRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6)) }.list()
    }

    /** R80: 나간 사람의 옛 이름을 지금 다른 팀원이 쓰면 그 사람 말과 가를 수 없다. 빼기는 정리 담당이 대신 */
    private fun requireNameFree(teamId: Long, me: kr.teamlog.team.Member) {
        if (me.status == "APPROVED") return
        val target = normName(me.chatName!!)
        val taken = db.sql("select chat_name from team_member where team_id = ? and status = 'APPROVED' and id <> ? and chat_name is not null").params(teamId, me.id)
            .query(String::class.java).list().any { normName(it ?: "") == target }
        check(!taken) { "지금 다른 팀원이 같은 대화 속 이름을 써요. 정리 담당에게 열람·삭제 요청으로 알려 주세요" }
    }

    /** P5 미리 보기: 빠질 내 말 수와 그중 결정 근거로 쓰인 인용 수(이름·별칭·연결한 계정 ID 기준, optOut과 같은 대상) */
    fun optOutPreview(teamId: Long, userId: Long): Map<String, Any?> {
        val me = members.requireFormerOrCurrent(teamId, userId)
        requireNameFree(teamId, me)
        val target = normName(me.chatName!!)
        val authors = db.sql("select distinct author_name from message where team_id = ? and not excluded").param(teamId)
            .query { rs, _ -> rs.getString(1) }.list().filter { normName(it) == target }
        val aliases = db.sql("select distinct unnest(author_aliases) from message where team_id = ? and not excluded").param(teamId)
            .query { rs, _ -> rs.getString(1) }.list().filter { normName(it) == target } + accounts(teamId, me.id)
        // 수만 개여도 바인딩이 늘지 않게 한 쿼리로 센다
        val (messages, quotes) = db.sql("""select count(*), coalesce(sum((select count(*) from decision_evidence e where e.message_id = m.id and m.body is not null)), 0) -- 원문이 지워진 말의 인용은 세지 않는다
               from message m where m.team_id = ? and not m.excluded and (m.author_name = any(?::text[]) or m.author_aliases && ?::text[])""")
            .params(teamId, authors.toTypedArray(), aliases.toTypedArray()).query { rs, _ -> rs.getLong(1) to rs.getLong(2) }.single()
        // P5: 근거가 내 말뿐인 결정(빼면 근거 없이 남는다)
        val sole = db.sql("""select count(*) from decision d where d.team_id = ? and d.status <> 'DISMISSED'
               and exists (select 1 from decision_evidence e join message m on m.id = e.message_id where e.decision_id = d.id and not m.excluded)
               and not exists (select 1 from decision_evidence e join message m on m.id = e.message_id where e.decision_id = d.id and not m.excluded
                               and not (m.author_name = any(?::text[]) or coalesce(m.author_aliases && ?::text[], false)))""")
            .params(teamId, authors.toTypedArray(), aliases.toTypedArray()).query(Long::class.java).single()
        val done = db.sql("select count(*) from opt_out where team_id = ? and chat_name = ?").params(teamId, me.chatName).query(Long::class.java).single() > 0
        return mapOf("chatName" to me.chatName, "messages" to messages, "quotes" to quotes, "soleDecisions" to sole, "done" to done)
    }

    @Transactional
    fun optOut(teamId: Long, userId: Long) {
        db.lockTeam(teamId)
        val me = members.requireFormerOrCurrent(teamId, userId)
        requireNameFree(teamId, me)
        val name = me.chatName ?: error("대화 속 이름이 아직 이어지지 않았어요. 정리 담당에게 이어 달라고 해 주세요")
        db.sql("insert into opt_out(team_id, chat_name) values (?, ?) on conflict do nothing").params(teamId, name).update()
        // 이름 비교는 업로드와 같은 normName(Kotlin)으로: DB 정규식과 공백 정의가 달라 새는 것을 막는다
        val target = normName(name)
        require(target.isNotEmpty()) { "대화 속 이름에 보이는 글자가 없어요" }
        // 연결한 슬랙·디스코드 ID로 쓴 글도: 이름이 달라도 같은 사람
        accounts(teamId, me.id).forEach { excludeAccount(teamId, it) }
        val authors = db.sql("select distinct author_name from message where team_id = ?").param(teamId)
            .query { rs, _ -> rs.getString(1) }.list().filter { normName(it) == target }
        val aliases = db.sql("select distinct unnest(author_aliases) from message where team_id = ?").param(teamId)
            .query { rs, _ -> rs.getString(1) }.list().filter { normName(it) == target }
        if (authors.isNotEmpty()) {
            db.sql("update message set body = null, excluded = true, author_aliases = null where team_id = :t and author_name in (:a)")
                .param("t", teamId).param("a", authors).update()
        }
        if (aliases.isNotEmpty()) {
            db.sql("update message set body = null, excluded = true, author_aliases = null where team_id = ? and author_aliases && ?::text[]")
                .params(teamId, aliases.toTypedArray()).update()
        }
        // R68: 이미 올린 회의의 참석자 머리 줄에서도 이름을 '팀원'으로(작성자가 '회의'라 위에서 걸리지 않음)
        db.sql("select m.id, m.body from message m join source s on s.id = m.source_id where m.team_id = ? and s.kind = 'MEETING' and m.author_name = '회의' and m.body like '참석자: %'")
            .param(teamId).query { rs, _ -> rs.getLong(1) to rs.getString(2) }.list().forEach { (id, body) ->
                val parts = body.removePrefix("참석자: ").split(", ")
                if (parts.any { normName(it) == target }) {
                    val fixed = "참석자: " + parts.joinToString(", ") { if (normName(it) == target) "팀원" else it }
                    db.sql("update message set body = ? where id = ?").params(fixed, id).update()
                }
            }
    }
}
