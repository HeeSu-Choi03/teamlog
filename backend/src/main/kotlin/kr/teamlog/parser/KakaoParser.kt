package kr.teamlog.parser

import java.security.MessageDigest

/**
 * 카카오톡 한국어 내보내기(.txt) 파서.
 * 브라우저용 TypeScript 구현(parser-ts/src/kakao.ts)과 결과가 같아야 한다: fixtures/kakao/ *.expected 참고.
 */
enum class KakaoFormat { ANDROID, IOS, PC, UNKNOWN }

data class KakaoMessage(
    val author: String,
    val at: String, // yyyy-MM-ddTHH:mm
    val seq: Int, // 같은 작성자·같은 분 안의 순번
    val body: String,
    val key: String,
)

data class KakaoParseResult(
    val format: KakaoFormat,
    val room: String,
    val skipped: Int,
    val messages: List<KakaoMessage>,
)

object KakaoParser {
    // TS와 같게: 줄은 \r\n|\n|\r 로만 나누고, 정규식 .은 모든 문자(DOT_MATCHES_ALL + matchEntire), 끝 공백은 스페이스·탭·줄바꿈만 지운다.
    private val LINE = Regex("\r\n|\n|\r")
    private val ALL = RegexOption.DOT_MATCHES_ALL
    private val HEADER_ROOM = Regex("^(.+) 님과 카카오톡 대화$", ALL)
    private val HEADER_SAVED = Regex("^저장한 날짜 : ")
    private val ANDROID = Regex("^(\\d{4})년 (\\d{1,2})월 (\\d{1,2})일 (오전|오후) (\\d{1,2}):(\\d{2}), (.*)$", ALL)
    private val IOS = Regex("^(\\d{4})\\. (\\d{1,2})\\. (\\d{1,2})\\. (오전|오후) (\\d{1,2}):(\\d{2}), (.*)$", ALL)
    private val PC_DATE = Regex("^-+ (\\d{4})년 (\\d{1,2})월 (\\d{1,2})일 .요일 -+$", ALL)
    private val PC_MSG = Regex("^\\[(.+?)\\] \\[(오전|오후) (\\d{1,2}):(\\d{2})\\] (.*)$", ALL)
    private val DATE_ONLY = Regex("^\\d{4}년 \\d{1,2}월 \\d{1,2}일 .요일$", ALL)
    // R176: PC 내보내기의 시각 없는 입장·퇴장 줄. 앞 메시지 본문에 붙지 않게(TS 파서와 같게)
    private val PC_SYSTEM = Regex("^.{1,40}님이 (?:들어왔습니다|나갔습니다|.{1,80}님을 초대했습니다|.{1,80}님을 내보냈습니다)\\.$")
    private const val SEP = " : "

    private class Draft(val author: String, val at: String, val body: StringBuilder)

    fun parse(text: String): KakaoParseResult {
        var format = KakaoFormat.UNKNOWN
        var room = ""
        var skipped = 0
        var pcDate: List<String>? = null
        var cur: Draft? = null
        val drafts = mutableListOf<Draft>()

        fun push(author: String, at: String, body: String) {
            cur = Draft(author, at, StringBuilder(body)).also { drafts += it }
        }
        fun timed(at: String, rest: String) {
            val i = rest.indexOf(SEP)
            if (i <= 0) { skipped++; cur = null; return }
            push(rest.substring(0, i), at, rest.substring(i + SEP.length))
        }

        for (line in text.removePrefix("\uFEFF").split(LINE)) {
            // 머리말은 첫 메시지 전에만(본문 속 같은 꼴의 줄은 본문으로 남긴다)
            val head = drafts.isEmpty()
            if (head && room.isEmpty()) HEADER_ROOM.matchEntire(line)?.let { room = it.groupValues[1]; return@let }?.let { continue }
            if (head && HEADER_SAVED.containsMatchIn(line)) continue
            ANDROID.matchEntire(line)?.let { m ->
                format = KakaoFormat.ANDROID
                val g = m.groupValues
                stamp(g[1], g[2], g[3], g[4], g[5], g[6])?.let { timed(it, g[7]) }
            }?.let { continue }
            IOS.matchEntire(line)?.let { m ->
                format = KakaoFormat.IOS
                val g = m.groupValues
                stamp(g[1], g[2], g[3], g[4], g[5], g[6])?.let { timed(it, g[7]) }
            }?.let { continue }
            PC_DATE.matchEntire(line)?.let { m ->
                format = KakaoFormat.PC
                pcDate = m.groupValues.subList(1, 4)
                cur = null
            }?.let { continue }
            val d = pcDate
            if (d != null) PC_MSG.matchEntire(line)?.let { m ->
                val g = m.groupValues
                stamp(d[0], d[1], d[2], g[2], g[3], g[4])?.let { push(g[1], it, g[5]) }
            }?.let { continue }
            if (DATE_ONLY.matches(line)) { cur = null; continue }
            if (pcDate != null && PC_SYSTEM.matches(line)) { cur = null; skipped++; continue } // 모바일 시스템 줄처럼 건너뛴 수로
            val c = cur
            if (c != null) { c.body.append('\n').append(line); continue }
            if (line.any { it != ' ' && it != '\t' }) skipped++
        }

        val seen = HashMap<String, Int>()
        val same = HashMap<String, Int>()
        val messages = drafts.map { dr ->
            val body = dr.body.toString().trimEnd(' ', '\t', '\n')
            val k = dr.author + "\u0001" + dr.at
            val seq = seen.getOrDefault(k, 0)
            seen[k] = seq + 1
            // 키에는 seq 대신 "작성자·분·본문이 모두 같은 메시지 중 몇 번째"를 넣는다(겹치는 내보내기 중복 방지)
            val sk = "$k\u0001$body"
            val occ = same.getOrDefault(sk, 0)
            same[sk] = occ + 1
            KakaoMessage(dr.author, dr.at, seq, body, sha16("$k\u0001$occ\u0001$body"))
        }
        return KakaoParseResult(format, room, skipped, messages)
    }

    private fun to24(ampm: String, h: Int) = if (ampm == "오전") (if (h == 12) 0 else h) else (if (h == 12) 12 else h + 12)

    /** R116: 없는 날짜·시각(2월 30일, 오후 13시)이면 null. 그 줄은 메시지 줄이 아니라 본문으로 본다(업로드 전체가 500으로 깨지지 않게) */
    private fun stamp(y: String, mo: String, d: String, ampm: String, h: String, mi: String): String? {
        val s = "$y-${p2(mo.toInt())}-${p2(d.toInt())}T${p2(to24(ampm, h.toInt()))}:$mi"
        return runCatching { java.time.LocalDateTime.parse(s) }.getOrNull()?.let { s }
    }

    private fun p2(n: Int) = n.toString().padStart(2, '0')

    private fun sha16(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(8)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /** fixtures/kakao/ *.expected 형식 */
    fun canonical(r: KakaoParseResult): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")
        val head = listOf("#format ${r.format.name.lowercase()}", "#room ${r.room}", "#skipped ${r.skipped}")
        val rows = r.messages.map { listOf(it.author, it.at, it.seq, it.key, esc(it.body)).joinToString("\t") }
        return (head + rows).joinToString("\n") + "\n"
    }
}
