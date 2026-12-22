package kr.teamlog.ledger

import kr.teamlog.team.requireOpen
import kr.teamlog.ingest.normName
import kr.teamlog.extract.DecisionExtractor
import kr.teamlog.extract.Extraction
import kr.teamlog.extract.ExtractionFailed
import kr.teamlog.notice.notice
import kr.teamlog.notice.recheckTodos
import kr.teamlog.parser.KakaoMessage
import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

data class EvidenceQuote(val author: String, val at: String, val body: String, val recordedBy: String? = null)

data class LedgerDecision(
    val id: Long,
    val topic: String,
    val value: String,
    val status: String,
    val history: List<String>, // 처음 값부터 지금 값까지
    val proposed: String? = null, // 확정 값과 다른 AI 후보
    val historyAt: List<String?> = emptyList(), // history와 같은 순서의 바뀐 시각(KST, 첫 이전 값은 모름 = null)
    val confirmedBy: String? = null, // 확인한 팀원의 단톡 이름(나간 사람은 null)
    val historyBy: List<String?> = emptyList(), // history와 같은 순서의 바꾼 사람(AI 정리면 "AI 정리", 첫 이전 값·나간 사람·V30 이전 기록은 null)
)

private val log = org.slf4j.LoggerFactory.getLogger(LedgerService::class.java)

const val CHUNK_CHARS = 12_000
const val MAX_PARTS = 40 // ponytail: 조각 수 상한만. 팀별 하루 토큰 상한은 비용을 재 보고

private val BAD_TYPES = setOf(Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.PRIVATE_USE, Character.UNASSIGNED)
private val SEEN_TYPES = setOf(
    Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER, Character.OTHER_LETTER,
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
    Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
    Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
)
private val BLANK_LOOKING = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)

/** 사람이 쓴 짧은 글(확정 값, 할 일): 1~200자, 제어·서식·줄 구분·짝 없는 서로게이트 거절, 보이는 글자 하나 이상 */
fun cleanText(v: String) = v.codePointCount(0, v.length) in 1..200 &&
    v.codePoints().noneMatch { (Character.getType(it).toByte() in BAD_TYPES && it != 0x200D) || it in 0xD800..0xDFFF } &&
    // 한글 채움 문자·점자 빈칸처럼 글자로 분류되지만 안 보이는 것은 빼고
    v.codePoints().anyMatch { Character.getType(it).toByte() in SEEN_TYPES && it !in BLANK_LOOKING }

/** 같은 할 일인지 볼 때: 한글 조합 방식(NFC)·앞뒤·겹친 공백 차이는 같은 것으로 */
fun sameTask(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC).replace(Regex("[\\s\\p{Z}]+"), " ").trim() // 전각 공백(U+3000)도

/** parts: 나눈 조각 수, failed: 읽지 못해 다음 정리로 미룬 조각 수 */
data class SummarizeResult(val parts: Int, val failed: Int)

/** 정리 진행(B2): step 1 메시지 읽기 … 4 이어 붙이기, done은 정리를 마친 메시지 수 */
data class SummarizeProgress(val step: Int, val total: Int, val done: Int, val authors: Int, val firstAt: String?, val lastAt: String?)

/** 메시지를 순서대로 본문 글자 수 limit 안팎으로 나눈다(메시지 하나가 limit보다 길면 그 하나로 한 조각) */
fun chunks(msgs: List<KakaoMessage>, limit: Int): List<List<KakaoMessage>> {
    val out = mutableListOf<MutableList<KakaoMessage>>()
    var size = 0
    for (m in msgs) {
        // 프롬프트 줄 길이에 맞춰: 줄바꿈은 " / "(3자)가 되고, 긴 본문은 MAX_BODY마다 머리(키·시각·작성자)가 붙는다
        val n = m.body.length + 2 * m.body.count { it == '\n' } + (m.author.length + 40) * (1 + m.body.length / DecisionExtractor.MAX_BODY)
        if (out.isEmpty() || size + n > limit) { out += mutableListOf<KakaoMessage>(); size = 0 }
        out.last() += m
        size += n
    }
    return out
}

/** 같은 주제 판단: 공백을 빼고 소문자로 */
fun normTopic(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC).filterNot { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }.lowercase() // 제로폭 등 서식 문자도 무시

/** 팀 단위로 장부·업로드·빼기를 한 줄로 세운다(동시 실행 때 중복·누락 방지) */
fun JdbcClient.lockTeam(teamId: Long) {
    sql("select pg_advisory_xact_lock(?)").param(teamId).query { _, _ -> 0 }.list()
}

/** 잠금을 기다리지 않는다: 다른 일이 잡고 있으면 false(배치 작업이 한 팀에 묶여 다음 팀을 못 하지 않게) */
fun JdbcClient.tryLockTeam(teamId: Long): Boolean = sql("select pg_try_advisory_xact_lock(?)").param(teamId).query(Boolean::class.java).single()

/**
 * 정리 결과를 결정 장부에 반영한다(기획안 4장):
 * - 같은 주제(공백·대소문자 무시)면 값이 바뀔 때만 바뀐 과정을 남기고, 걸린 할 일은 "다시 확인"
 * - 근거는 저장된 메시지에만 걸고, 빠진(빼기) 메시지는 AI에 보내지도, 근거로 걸지도 않는다
 * - 팀원이 확정(CONFIRMED)한 결정은 AI가 값도 상태도 바꾸지 않는다. 다른 값은 후보(proposed)로만 둔다
 */
@Service
class LedgerService(
    private val db: JdbcClient,
    private val members: MembershipService,
    private val extractor: DecisionExtractor,
    private val tx: TransactionTemplate,
    private val retention: kr.teamlog.team.RetentionService,
) {
    /**
     * 아직 정리하지 않은 메시지(빼기 제외)만 모아, 글자 수 limit 단위로 나눠 차례로 정리한다.
     * 조각마다 지금 장부를 같이 보내 주제 이름을 맞추고, 반영과 "정리함" 표시는 한 트랜잭션에서. AI 호출은 트랜잭션 밖에서.
     */
    /** 정리해도 되는 팀인지(백그라운드로 넘기기 전에 바로 알려 준다) */
    fun requireSummarizable(teamId: Long, userId: Long): Long {
        val me = members.requireApproved(teamId, userId)
        db.requireOpen(teamId)
        val scheduled = db.sql("select deletion_scheduled_at is not null from team where id = ?").param(teamId).query(Boolean::class.java).single()
        check(!scheduled) { "삭제가 예약된 팀은 정리하지 않아요" } // 지울 대화를 AI로 보내지 않게
        check(!retention.rawExpired(teamId)) { "보관 기간이 지난 팀은 정리하지 않아요" }
        return me.id
    }

    fun summarize(teamId: Long, userId: Long, limit: Int = CHUNK_CHARS, progress: (SummarizeProgress) -> Unit = {}): SummarizeResult {
        val meId = requireSummarizable(teamId, userId)
        val msgs = read(teamId, "not summarized", emptyMap())
        var p = SummarizeProgress(1, msgs.size, 0, 0, msgs.firstOrNull()?.at, msgs.lastOrNull()?.at)
        progress(p)
        p = p.copy(step = 2, authors = msgs.map { it.author }.toSet().size); progress(p)
        p = p.copy(step = 3); progress(p)
        // ponytail: 같은 팀이 동시에 정리를 누르면 같은 조각을 두 번 보낼 수 있다(먼저 끝난 쪽만 반영). 비용이 문제되면 팀별 실행 중 표시로
        val parts = chunks(msgs, limit).take(MAX_PARTS) // R125: 한 번에 보내는 조각 상한. 나머지는 정리 안 된 채 남아 다음 정리로
        var failed = 0
        val added = IntArray(2) // 이번 정리가 실제로 넣은 결정·할 일(그사이 다른 사람이 빼거나 넣어도 섞이지 않게)
        for (planned in parts) {
            // 조각마다 다시 확인한다: 정리 도중 삭제 예약·끝남·내보내짐이면 더 보내지 않는다
            requireSummarizable(teamId, userId)
            progress(p) // 작업이 실패로 바뀌었으면 여기서 멈춘다(보내기 전)
            // 보내기 직전에 다시 읽는다: 그사이 빼기된 메시지는 보내지 않는다
            val keys = planned.map { it.key }
            val chunk = read(teamId, "msg_key in (:k)", mapOf("k" to keys))
            if (chunk.isEmpty()) { apply(teamId, Extraction(), keys); p = p.copy(done = p.done + planned.size); progress(p); continue }
            val known = db.sql("select topic, value, evidence_at from decision where team_id = ? and status <> 'DISMISSED' order by updated_at desc limit 300").param(teamId) // R125: 프롬프트가 장부 크기만큼 커지지 않게
                // 값을 먼저 자르고 기준 시각을 붙인다(긴 값에 기준 시각이 잘려 사라지지 않게)
                .query { rs, _ -> rs.getString(1) to (DecisionExtractor.clean(rs.getString(2), 200) + (rs.getTimestamp(3)?.let { " (기준 ${it.toLocalDateTime().toString().take(16)})" } ?: "")) }
                .list().toMap()
            // 한 조각이 계속 실패해도 뒤 조각은 간다(AI 응답·연결·저장 실패 모두). 실패 조각은 표시하지 않아 다음 정리에서 다시 보낸다
            val ok = try {
                val ex = extractor.extract(chunk, known)
                progress(p) // AI를 기다리는 사이 실패로 바뀌었으면 저장하지 않는다
                apply(teamId, ex, keys).forEachIndexed { i, n -> added[i] += n }; true
            } catch (e: ExtractionFailed) {
                failed++; false
            } catch (e: kr.teamlog.llm.AiUnavailable) { // R125: 빈 응답도 그 조각만 실패로
                failed++; log.warn("정리 조각 실패(AI 빈 응답) team={}", teamId); false
            } catch (e: org.springframework.web.client.RestClientException) {
                failed++; log.warn("정리 조각 실패(AI 연결) team={}: {}", teamId, e.javaClass.simpleName); false
            } catch (e: org.springframework.dao.DataAccessException) {
                // 우리 쪽 버그(스키마·제약)일 수 있어 남긴다. 메시지에는 SQL 값이 들어갈 수 있어 종류만
                failed++; log.error("정리 조각 실패(저장) team={}: {}", teamId, e.javaClass.simpleName); false
            }
            if (ok) p = p.copy(done = p.done + planned.size)
            progress(p) // 실패 조각에서도 불러 작업이 살아 있다고 남긴다(멈춤 판정·같이 도는 두 번째 작업 막기)
        }
        progress(p.copy(step = 4))
        // 새로 생긴 결정·할 일이 있을 때만 알린다
        if (added[0] > 0 || added[1] > 0) db.notice(teamId, "SUMMARIZED", actorId = meId, decisions = added[0], todos = added[1])
        return SummarizeResult(parts.size, failed)
    }

    private fun read(teamId: Long, where: String, extra: Map<String, Any>): List<KakaoMessage> =
        db.sql("select msg_key, author_name, at, seq, body from message where team_id = :t and $where and not excluded and body is not null order by at, seq, id")
            .param("t", teamId).params(extra)
            .query { rs, _ -> KakaoMessage(rs.getString(2), rs.getTimestamp(3).toLocalDateTime().toString().take(16), rs.getInt(4), rs.getString(5), rs.getString(1)) }
            .list()

    /**
     * done: 이번 반영으로 정리를 마친 메시지 키.
     * 다른 정리가 이미 표시한 메시지에서 나온 항목은 버리고, 이번에 처음 표시한 메시지를 근거로 댄 항목만 반영한다(옛 결과가 새 결과를 덮지 않게)
     */
    /** actorUserId: 사람이 직접 기록했으면 그 사람(그 사람에게는 '바뀌었을 수 있어요' 알림을 보내지 않는다) */
    fun apply(teamId: Long, ex: Extraction, done: List<String> = emptyList(), actorUserId: Long? = null): IntArray {
        val added = IntArray(2)
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            db.requireOpen(teamId) // 정리가 도는 사이 끝나는 날이 지나면 저장하지 않는다
            var use = ex
            if (done.isNotEmpty()) {
                val fresh = db.sql("update message set summarized = true where team_id = :t and msg_key in (:k) and not summarized returning msg_key")
                    .param("t", teamId).param("k", done).query { rs, _ -> rs.getString(1) }.set()
                if (fresh.isEmpty()) return@executeWithoutResult
                if (fresh.size < done.size) {
                    use = Extraction(ex.decisions.filter { d -> d.evidence.all { it in fresh } }, ex.todos.filter { t -> t.evidence.all { it in fresh } })
                }
            }
            val actor = actorUserId?.let { u -> db.sql("select id from team_member where team_id = ? and user_id = ?").params(teamId, u).query(Long::class.java).optional().orElse(null) }
            applyInTx(teamId, use, actor).copyInto(added)
        }
        return added
    }

    /** 새로 생긴(되살아난) 결정 수, 새 할 일 수 */
    private fun applyInTx(teamId: Long, ex: Extraction, actorId: Long? = null): IntArray {
        val added = IntArray(2)
        // 근거 중 하나라도 빼기됐거나 원문이 지워졌으면 아무것도 돌려주지 않는다(AI를 기다리는 사이 빠진 말에서 나온 값이 남지 않게)
        fun ids(keys: List<String>): List<Long> {
            if (keys.isEmpty()) return emptyList()
            val rows = db.sql("select id, excluded or body is null from message where team_id = :t and msg_key in (:k)")
                .param("t", teamId).param("k", keys).query { rs, _ -> rs.getLong(1) to rs.getBoolean(2) }.list()
            return if (rows.any { it.second }) emptyList() else rows.map { it.first }
        }

        for (d in ex.decisions) {
            val ev = ids(d.evidence)
            if (ev.isEmpty()) continue
            val topic = d.topic.trim()
            if (normTopic(topic).isEmpty()) continue // 보이지 않는 글자뿐인 주제는 서로 합쳐지므로 버린다
            val status = if (d.status == "confirmed") "AI_CONFIDENT" else "NEEDS_CHECK"
            // 근거 메시지 중 가장 늦은 시각: 이보다 이른 근거로는 장부 값을 되돌리지 않는다(겹친·늦은 내보내기)
            val evAt = db.sql("select max(at) from message where id in (:ids)").param("ids", ev).query { rs, _ -> rs.getTimestamp(1) }.single()
            val cur = db.sql("select id, value, status, proposed, evidence_at from decision where team_id = ? and topic_norm = ?").params(teamId, normTopic(topic))
                .query { rs, _ -> listOf<Any?>(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getTimestamp(5)) }.optional().orElse(null)
            val id: Long
            if (cur == null) {
                added[0]++
                id = db.sql("insert into decision(team_id, topic, topic_norm, value, status, evidence_at) values (?, ?, ?, ?, ?, ?) returning id")
                    .params(teamId, topic, normTopic(topic), d.value, status, evAt).query(Long::class.java).single()
                db.sql("insert into decision_change(decision_id, old_value, new_value, by_ai) values (?, ?, ?, true)")
                    .params(listOf<Any?>(id, d.previous, d.value)).update()
            } else {
                id = cur[0] as Long
                val value = cur[1] as String
                val older = (cur[4] as java.sql.Timestamp?)?.let { evAt.before(it) } ?: false
                db.sql("update decision set evidence_at = greatest(evidence_at, ?) where id = ?").params(evAt, id).update()
                if (older || (cur[2] == "DISMISSED" && value == d.value)) {
                    // 장부 값보다 이른 근거, 또는 결정 아님으로 뺀 값이 그대로 다시 나옴: 근거만 붙이고 값·상태는 그대로
                } else if (cur[2] == "CONFIRMED") {
                    // 사람이 확정한 값: 값·상태는 그대로, 다른 값이면 후보로만(같은 후보는 한 번)
                    val proposed = d.value.takeIf { it != value }
                    if (proposed != cur[3]) {
                        db.sql("update decision set proposed = ? where id = ?").params(listOf<Any?>(proposed, id)).update()
                        if (proposed != null) db.notice(teamId, "PROPOSED", actorId = actorId, decisionId = id, value = proposed)
                    }
                } else if (value != d.value) {
                    db.sql("insert into decision_change(decision_id, old_value, new_value, by_ai) values (?, ?, ?, true)").params(id, value, d.value).update()
                    // 결정 아님으로 뺀 주제가 다른 값으로 돌아오면 사람이 다시 보게 확인 필요로
                    db.sql("update decision set value = ?, status = ?, updated_at = now() where id = ?").params(d.value, if (cur[2] == "DISMISSED") "NEEDS_CHECK" else status, id).update()
                    if (cur[2] == "DISMISSED") added[0]++
                    db.recheckTodos(teamId, id, actorId)
                }
            }
            for (m in ev) db.sql("insert into decision_evidence values (?, ?) on conflict do nothing").params(id, m).update()
        }

        // R167: 팀 할 일 이름은 한 번만 읽는다(할 일마다 전체를 읽지 않게). 이번에 넣은 것도 더해 같은 조각 안 중복을 막는다
        val byTask = db.sql("select id, task from todo where team_id = ?").param(teamId).query { rs, _ -> rs.getLong(1) to rs.getString(2) }.list()
            .groupBy({ sameTask(it.second) }, { it.first }).mapValues { it.value.toMutableList() }.toMutableMap()
        for (t in ex.todos) {
            if (ids(t.evidence).isEmpty()) continue
            val task = sameTask(t.task) // 직접 더한 할 일과 같은 기준으로 저장·비교
            if (task.isEmpty()) continue
            // 예전에 정규화 없이 저장된 이름(겹친 공백 등)도 같은 기준으로 찾는다
            val same = byTask[task].orEmpty()
            if (same.isNotEmpty()) {
                // 먼저 생긴 할 일이 나중에 생긴 결정에 걸리도록, 아직 연결이 없는 같은 이름 할 일을 모두 잇는다
                t.decision?.let { topic ->
                    for (sid in same) db.sql("update todo set decision_id = (select id from decision where team_id = ? and topic_norm = ? and status <> 'DISMISSED') where id = ? and decision_id is null")
                        .params(teamId, normTopic(topic), sid).update()
                }
                continue
            }
            // R166: AI가 낸 이름은 공백·정규화가 달라도 같은 이름으로 찾는다("민수 " → 민수). 둘 이상 맞으면 맡기지 않는다
            val owner = t.owner?.let { o ->
                db.sql("select id, chat_name from team_member where team_id = ? and status = 'APPROVED' and chat_name is not null").param(teamId)
                    .query { rs, _ -> rs.getLong(1) to rs.getString(2) }.list().filter { normName(it.second) == normName(o) }.singleOrNull()?.first
            }
            // 결정에 걸어 두어야 그 결정이 바뀔 때 "다시 확인"이 켜진다
            val decisionId = t.decision?.let {
                db.sql("select id from decision where team_id = ? and topic_norm = ? and status <> 'DISMISSED'").params(teamId, normTopic(it)).query(Long::class.java).optional().orElse(null)
            }
            val due = t.due?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            val newId = db.sql("insert into todo(team_id, task, owner_id, decision_id, due) values (?, ?, ?, ?, ?) returning id")
                .params(listOf<Any?>(teamId, task, owner, decisionId, due)).query(Long::class.java).single()
            byTask.getOrPut(task) { mutableListOf() }.add(newId)
            added[1]++
        }
        return added
    }

    /**
     * 팀원이 값을 확정한다. value는 지금 값(후보 버리기), 후보 값(후보 받기), 직접 고친 값 중 하나.
     * 확정하면 후보는 지워지고, 값이 바뀌었으면 바뀐 과정과 "다시 확인"을 남긴다.
     */
    fun confirm(teamId: Long, userId: Long, decisionId: Long, value: String, expected: String? = null) {
        val v = value.trim()
        require(cleanText(v)) { "결정 값은 1~200자로 적어 주세요" }
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            val me = members.requireApproved(teamId, userId) // 잠근 뒤에 본다(그사이 내보내졌으면 막게)
            db.requireOpen(teamId)
            val cur = current(teamId, decisionId)
            // 화면이 보던 값과 지금 값이 다르면(그사이 정리·고침) 모르는 새 값을 덮지 않는다
            check(expected == null || expected == cur) { "그사이 값이 바뀌었어요. 다시 확인해 주세요" }
            // 이미 같은 값으로 확정돼 있으면 처음 확정한 사람을 그대로 두고 후보만 버린다
            val confirmed = db.sql("select status = 'CONFIRMED' from decision where id = ? and team_id = ?").params(decisionId, teamId).query { rs, _ -> rs.getBoolean(1) }.single()
            if (confirmed && cur == v) {
                db.sql("update decision set proposed = null where id = ? and team_id = ?").params(decisionId, teamId).update()
                return@executeWithoutResult
            }
            if (cur != v) {
                db.sql("insert into decision_change(decision_id, old_value, new_value, changed_by) values (?, ?, ?, ?)").params(decisionId, cur, v, me.id).update()
                db.recheckTodos(teamId, decisionId, me.id)
            }
            db.sql("update decision set value = ?, status = 'CONFIRMED', confirmed_by = ?, proposed = null, updated_at = now() where id = ? and team_id = ?")
                .params(v, me.id, decisionId, teamId).update()
            db.notice(teamId, "CONFIRMED", memberId = me.id, actorId = me.id, decisionId = decisionId, value = v)
        }
    }

    /** B9 '아직 안 정했어요': 확인됐든 AI가 정했든 확인 필요로 돌린다(풀기와 달리 AI 값에도) */
    fun reopen(teamId: Long, userId: Long, decisionId: Long, expected: String? = null) {
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            val me = members.requireApproved(teamId, userId)
            db.requireOpen(teamId)
            val v = current(teamId, decisionId)
            same(expected, v)
            // R165: 확인된 결정을 돌리면 풀기와 같이 팀에 알린다(풀기 알림을 피해 가지 못하게)
            val wasConfirmed = db.sql("select status = 'CONFIRMED' from decision where id = ? and team_id = ?").params(decisionId, teamId).query(Boolean::class.java).list().firstOrNull() == true
            check(db.sql("update decision set status = 'NEEDS_CHECK', confirmed_by = null, proposed = null, updated_at = now() where id = ? and team_id = ? and status in ('CONFIRMED', 'AI_CONFIDENT')").params(decisionId, teamId).update() == 1) { "이미 확인 필요 상태예요" }
            if (wasConfirmed) db.notice(teamId, "UNCONFIRMED", memberId = me.id, actorId = me.id, decisionId = decisionId, value = v)
        }
    }

    /** 확정을 푼다: 다음 정리부터 AI가 다시 값을 바꿀 수 있다. 확정되지 않은 결정은 그대로 둔다 */
    fun unconfirm(teamId: Long, userId: Long, decisionId: Long, expected: String? = null) {
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            val me = members.requireApproved(teamId, userId)
            db.requireOpen(teamId)
            val v = current(teamId, decisionId)
            same(expected, v)
            val n = db.sql("update decision set status = 'NEEDS_CHECK', confirmed_by = null, proposed = null, updated_at = now() where id = ? and team_id = ? and status = 'CONFIRMED'").params(decisionId, teamId).update()
            if (n == 1) db.notice(teamId, "UNCONFIRMED", memberId = me.id, actorId = me.id, decisionId = decisionId, value = v) // R93: 누가 풀었는지 팀이 안다(끌 수 없는 알림)
        }
    }

    /** 결정 아님: 장부에서 뺀다. 걸린 할 일은 결정 연결만 풀린다 */
    fun dismiss(teamId: Long, userId: Long, decisionId: Long, expected: String? = null) {
        tx.executeWithoutResult {
            db.lockTeam(teamId)
            members.requireApproved(teamId, userId)
            db.requireOpen(teamId)
            same(expected, current(teamId, decisionId))
            // 사람이 확인한 값은 한 번에 빼지 않는다: 먼저 확인을 풀어야(누구나 지우는 일을 막고 기록을 남기게)
            check(db.sql("select status <> 'CONFIRMED' from decision where id = ? and team_id = ?").params(decisionId, teamId).query { rs, _ -> rs.getBoolean(1) }.single()) { "확인된 결정은 먼저 확인을 풀어 주세요" }
            db.sql("update decision set status = 'DISMISSED', confirmed_by = null, proposed = null, updated_at = now() where id = ? and team_id = ?").params(decisionId, teamId).update()
            db.sql("update todo set decision_id = null, recheck = false where decision_id = ? and team_id = ?").params(decisionId, teamId).update()
            db.sql("update decision_report set resolved_at = now() where decision_id = ? and resolved_at is null").param(decisionId).update() // R136: 뺀 결정의 신고는 받은편지에 남기지 않는다
        }
    }

    /** R136: 화면이 보던 값과 지금 값이 다르면 모르는 새 값에 손대지 않는다(confirm과 같게) */
    private fun same(expected: String?, cur: String) = check(expected == null || expected == cur) { "그사이 값이 바뀌었어요. 다시 확인해 주세요" }

    /** 이 팀의 결정이면 지금 값, 아니면 다른 팀 결정과 없는 결정을 같은 오류로 */
    private fun current(teamId: Long, decisionId: Long): String =
        db.sql("select value from decision where id = ? and team_id = ? and status <> 'DISMISSED'").params(decisionId, teamId)
            .query { rs, _ -> rs.getString(1) }.optional().orElseThrow { AccessDenied("결정을 찾지 못했어요") }

    /** 결정의 근거 대화(최근 3개). 빼기했거나 보관 기간이 지나 본문이 지워진 메시지, 나갔거나 내보내진 팀원의 말은 안 보인다 */
    fun evidence(teamId: Long, userId: Long, decisionId: Long): List<EvidenceQuote> {
        members.requireApproved(teamId, userId)
        current(teamId, decisionId) // 결정 아님으로 뺀 결정은 근거도 없음
        // 나간·내보내진 사람: 대화 속 이름(normName)과 연결한 슬랙·디스코드 ID로 가린다(약속 보드의 "나간 팀원"과 같게)
        // 다시 요청해 기다리는(PENDING)·거절된 옛 팀원도 다시 승인되기 전까지는 가린다
        // R67: 같은 이름·같은 계정으로 지금 승인된 팀원이 있으면 그 사람 말이라 가리지 않는다
        val approvedNames = db.sql("select chat_name from team_member where team_id = ? and status = 'APPROVED' and chat_name is not null")
            .param(teamId).query(String::class.java).list().filterNotNull().map { kr.teamlog.ingest.normName(it) }.toSet()
        val goneNames = db.sql("select chat_name from team_member where team_id = ? and status <> 'APPROVED' and chat_name is not null")
            .param(teamId).query(String::class.java).list().filterNotNull().map { kr.teamlog.ingest.normName(it) }.toSet() - approvedNames
        val goneIds = db.sql(
            """select a.provider || ':' || a.ext_id from member_account a join team_member m on m.id = a.member_id
               where a.team_id = ? and m.status <> 'APPROVED'
                 and not exists (select 1 from member_account x join team_member y on y.id = x.member_id
                                 where x.team_id = a.team_id and y.status = 'APPROVED' and x.provider = a.provider and x.ext_id = a.ext_id)""",
        ).param(teamId).query(String::class.java).list().filterNotNull().toSet()
        return db.sql(
            """select m.author_name, to_char(m.at, 'YYYY-MM-DD"T"HH24:MI'),
                      case when length(m.body) > 300 then left(m.body, 300) || '…' else m.body end, coalesce(m.author_aliases, '{}'),
                      case when s.kind = 'NOTE' then coalesce(u.chat_name, u.written_name, '나간 팀원') end
               from decision_evidence e join decision d on d.id = e.decision_id join message m on m.id = e.message_id
               left join source s on s.id = m.source_id
               left join team_member u on u.id = s.uploaded_by and u.status = 'APPROVED'
               where d.team_id = ? and d.id = ? and d.status <> 'DISMISSED' and m.team_id = d.team_id and not m.excluded and m.body is not null
               order by m.at desc, m.seq desc limit 50""",
        ).params(teamId, decisionId).query { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            val aliases = (rs.getArray(4).array as Array<String?>).filterNotNull()
            val gone = kr.teamlog.ingest.normName(rs.getString(1)) in goneNames || aliases.any { it in goneIds || kr.teamlog.ingest.normName(it) in goneNames }
            if (gone) null else EvidenceQuote(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(5))
        }.list().filterNotNull().take(3)
    }

    fun decisions(teamId: Long, userId: Long): List<LedgerDecision> {
        members.requireApproved(teamId, userId)
        // history: 첫 기록의 이전 값(있으면) + 각 기록의 새 값
        return db.sql(
            """select d.id, d.topic, d.value, d.status, d.proposed,
                      coalesce((select array_agg(v order by o) from (
                          select c.old_value v, c.id * 2 o from decision_change c
                            where c.decision_id = d.id and c.old_value is not null
                              and c.id = (select min(id) from decision_change where decision_id = d.id)
                          union all
                          select c.new_value, c.id * 2 + 1 from decision_change c where c.decision_id = d.id) h), '{}'),
                      coalesce((select array_agg(a order by o) from (
                          select null::text a, c.id * 2 o from decision_change c
                            where c.decision_id = d.id and c.old_value is not null
                              and c.id = (select min(id) from decision_change where decision_id = d.id)
                          union all
                          select to_char(c.changed_at at time zone 'Asia/Seoul', 'YYYY-MM-DD"T"HH24:MI:SS'), c.id * 2 + 1 from decision_change c where c.decision_id = d.id) h), '{}'),
                      coalesce((select array_agg(a order by o) from (
                          select null::text a, c.id * 2 o from decision_change c
                            where c.decision_id = d.id and c.old_value is not null
                              and c.id = (select min(id) from decision_change where decision_id = d.id)
                          union all
                          select case when c.by_ai then 'AI 정리' else (select coalesce(m.chat_name, m.written_name) from team_member m where m.id = c.changed_by and m.status = 'APPROVED') end,
                                 c.id * 2 + 1 from decision_change c where c.decision_id = d.id) h), '{}'),
                      (select coalesce(m.chat_name, m.written_name) from team_member m where m.id = d.confirmed_by and m.status = 'APPROVED')
               from decision d where d.team_id = ? and d.status <> 'DISMISSED' order by d.updated_at desc""",
        ).param(teamId).query { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            LedgerDecision(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), (rs.getArray(6).array as Array<String>).toList(), rs.getString(5),
                (rs.getArray(7).array as Array<String?>).toList(), rs.getString(9), (rs.getArray(8).array as Array<String?>).toList())
        }.list()
    }
}
