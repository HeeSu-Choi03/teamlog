package kr.teamlog.ingest

/**
 * 회의 받아쓰기·회의록 텍스트를 말한 사람별 덩어리로 나눈다(기획안 3-4: 앱별 파서는 두지 않는다).
 * 알아보는 모양은 셋뿐: "이름 00:00" 머리줄(클로바노트 등), "이름: 내용", 자막(srt·vtt)의 시간 줄과 <v 이름>.
 * 이름은 known()이 아는 것(팀원·외부 참석자·"참석자 1" 같은 번호 이름)만 말한 사람으로 본다: "회의 결론: 18일"을 사람으로 읽지 않게.
 * 모르는 이름의 "이름 00:00" 줄은 새 덩어리로 끊고 unsure로 표시한다("하린님 00:10"이 앞 사람 말에 붙지 않게). 그 줄 자체도 본문에 남긴다.
 * ponytail: 요약의 "하린: 발표 자료"(할 일 목록)도 하린의 말로 읽는다. 받아쓰기/요약을 화면에서 고르게 되면 요약에선 끄기
 */
object MeetingText {
    data class Turn(val speaker: String?, val offsetSec: Long, val text: String, val unsure: Boolean = false)

    const val MAX_TURN = 2000 // 한 덩어리 최대 글자 수(긴 받아쓰기가 한 메시지로 정리 묶음을 넘치지 않게)
    val GENERIC = Regex("""(참석자|화자|발화자|speaker)\s*\d{1,3}""", RegexOption.IGNORE_CASE)
    private val CUE = Regex("""^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[.,]\d{3}\s*-->.*$""")
    private val HEADER = Regex("""^([^:：]{1,30}?)\s+(?:(\d{1,2}):)?(\d{1,2}):(\d{2})$""")
    private val COLON = Regex("""^([^:：]{1,30}?)\s*[:：]\s*(.+)$""")
    private val VOICE = Regex("""^<v(?:\.[^\s>]*)?\s+([^>]{1,30})>(.*)$""")
    // 자막 태그만(길이 제한: 닫는 >가 없는 긴 줄에서 느려지지 않게). 본문의 a<b, List<String>은 건드리지 않는다
    private val TAG = Regex("""</?(?:v|c|i|b|u|lang|ruby|rt)(?:[.\s][^<>\n]{0,100})?>|<\d{2}:\d{2}[^<>\n]{0,12}>""")
    private val BLOCK = Regex("""^(NOTE|STYLE|REGION)\b.*""")

    private fun sec(h: String?, m: String, s: String) = (h?.toLong() ?: 0) * 3600 + m.toLong() * 60 + s.toLong()

    fun turns(text: String, known: (String) -> Boolean): List<Turn> {
        val lines = text.split(Regex("\r\n|\n|\r"))
        // 실제 자막 시간 줄이 있을 때만 자막으로 본다(본문의 "A --> B" 때문에 숫자 줄·NOTE 줄이 사라지지 않게)
        val subtitle = lines.any { CUE.matches(it.trim()) }
        val out = mutableListOf<Turn>()
        var speaker: String? = null
        var unsure = false
        var offset = 0L
        var skipBlock = false
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotBlank()) out += Turn(speaker, offset, buf.toString().trim(), unsure)
            buf.clear()
        }
        fun add(s: String) {
            val line = (if (subtitle) TAG.replace(s, "") else s).trim()
            for (t in kr.teamlog.extract.DecisionExtractor.split(line, MAX_TURN)) { // 아주 긴 한 줄도 나눈다
                if (t.isEmpty()) continue
                if (buf.isNotEmpty() && buf.length + t.length > MAX_TURN) flush()
                if (buf.isNotEmpty()) buf.append('\n')
                buf.append(t)
            }
        }
        fun start(name: String?, sure: Boolean) { flush(); speaker = name; unsure = !sure }
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) { flush(); skipBlock = false; continue }
            if (skipBlock) continue
            if (subtitle) {
                if (line.startsWith("WEBVTT") || line.all { it.isDigit() }) continue
                if (BLOCK.matches(line)) { skipBlock = true; continue }
                CUE.matchEntire(line)?.let { start(null, true); offset = sec(it.groupValues[1].ifEmpty { null }, it.groupValues[2], it.groupValues[3]); continue }
            }
            VOICE.matchEntire(line)?.let { val n = it.groupValues[1].trim(); start(n, known(n)); add(it.groupValues[2]); continue }
            if (!subtitle) HEADER.matchEntire(line)?.let { // R170: 자막은 CUE가 시각을 준다(본문 "오후 3:30"을 머리줄로 읽지 않게)
                val n = it.groupValues[1].trim()
                start(n, known(n))
                offset = sec(it.groupValues[2].ifEmpty { null }, it.groupValues[3], it.groupValues[4])
                if (unsure) add(line) // 머리줄이 아니라 본문("다음 회의 10:00")일 수도 있어 남긴다
                continue
            }
            COLON.matchEntire(line)?.takeIf { known(it.groupValues[1].trim()) }?.let { start(it.groupValues[1].trim(), true); add(it.groupValues[2]); continue }
            add(line)
        }
        flush()
        return out
    }
}
