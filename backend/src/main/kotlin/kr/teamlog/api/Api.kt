package kr.teamlog.api

import jakarta.servlet.http.HttpServletRequest
import kr.teamlog.ask.AskService
import kr.teamlog.board.BoardService
import kr.teamlog.ingest.IngestService
import kr.teamlog.ledger.LedgerService
import kr.teamlog.team.AccessDenied
import kr.teamlog.team.MembershipService
import kr.teamlog.team.RetentionService
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.MethodParameter
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.*
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * CSRF 두 번째 겹(S-04): 바꾸는 요청(POST·PUT·PATCH·DELETE)에 브라우저가 붙인 Origin(없으면 Referer)이
 * 이 서버(Host·X-Forwarded-Host)나 화면 주소(teamlog.web-url)와 다르면 403. 둘 다 없으면(서버 간 호출·슬랙 이벤트) 통과
 */
@Component
class SameOrigin(@Value("\${teamlog.web-url:/}") webUrl: String) : org.springframework.web.filter.OncePerRequestFilter() {
    private val web = runCatching { java.net.URI(webUrl).let { if (it.host == null) null else "${it.host}:${port(it)}" } }.getOrNull()
    private fun port(u: java.net.URI) = if (u.port > 0) u.port else if (u.scheme == "https") 443 else 80
    override fun doFilterInternal(req: HttpServletRequest, res: jakarta.servlet.http.HttpServletResponse, chain: jakarta.servlet.FilterChain) {
        if (req.method in setOf("POST", "PUT", "PATCH", "DELETE")) {
            val from = (req.getHeader("Origin")?.takeIf { it != "null" } ?: req.getHeader("Referer"))
                ?.let { runCatching { java.net.URI(it) }.getOrNull() }
            val bad = req.getHeader("Origin") == "null" || (from != null && from.host != null && "${from.host}:${port(from)}" !in setOfNotNull(
                // 포트는 확인할 Origin이 아니라 프록시가 알려 준 스킴에서(같은 호스트의 다른 포트를 통과시키지 않게)
                web, req.getHeader("X-Forwarded-Host")?.let { h -> if (':' in h) h else "$h:${if ((req.getHeader("X-Forwarded-Proto") ?: req.scheme) == "https") 443 else 80}" }, "${req.serverName}:${req.serverPort}"))
            if (bad) { res.sendError(403, "다른 사이트에서 보낸 요청이에요"); return }
        }
        chain.doFilter(req, res)
    }
}

/** 요청한 사람(app_user.id). 컨트롤러 인자로 받는다 */
data class Me(val userId: Long)

class Unauthenticated : RuntimeException("로그인이 필요해요")

/**
 * 현재 사용자 고르기: 세션 쿠키(메일 코드·카카오 로그인). 개발 설정(teamlog.dev-auth=true + local 프로필)에서는 X-Dev-User 헤더도.
 * CSRF: 쿠키가 SameSite=Lax라 다른 사이트에서 보낸 POST·PUT·DELETE에는 쿠키가 붙지 않는다. 바꾸는 요청은 GET으로 만들지 않는다
 */
const val SESSION_COOKIE = "tl_session"
@Component
class MeResolver(
    @Value("\${teamlog.dev-auth:false}") devAuthSetting: Boolean,
    env: org.springframework.core.env.Environment,
    private val auth: kr.teamlog.auth.AuthService,
) : HandlerMethodArgumentResolver, WebMvcConfigurer {
    // 환경변수 하나(TEAMLOG_DEV_AUTH)로 운영에서 켜지지 않게 local 프로필일 때만
    private val devAuth = devAuthSetting && env.acceptsProfiles(org.springframework.core.env.Profiles.of("local"))
    override fun supportsParameter(p: MethodParameter) = p.parameterType == Me::class.java
    override fun resolveArgument(p: MethodParameter, m: ModelAndViewContainer?, req: NativeWebRequest, b: WebDataBinderFactory?): Me {
        val http = req.nativeRequest as HttpServletRequest
        http.cookies?.firstOrNull { it.name == SESSION_COOKIE }?.value?.let { auth.userOf(it) }?.let {
            // 동의 전에는 AuthApi(내 계정·동의·탈퇴·로그아웃)만. 경로 문자열은 ..로 돌려 쓸 수 있어 컨트롤러로 본다
            if (p.containingClass != AuthApi::class.java && !auth.agreed(it)) throw kr.teamlog.auth.NeedConsent()
            return Me(it)
        }
        if (!devAuth) throw Unauthenticated()
        val id = http.getHeader("X-Dev-User")?.toLongOrNull() ?: throw Unauthenticated()
        return Me(id)
    }
    override fun addArgumentResolvers(r: MutableList<HandlerMethodArgumentResolver>) { r += this }
}

/** 오류를 상태 코드로: 권한 403, 로그인 401, 잘못된 입력 400, 지금 상태로 안 됨 409. 메시지는 화면에 그대로 보여 줄 한국어 문장 */
@RestControllerAdvice
class Errors {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)
    private fun pd(s: HttpStatus, e: Exception) = ProblemDetail.forStatusAndDetail(s, e.message ?: "요청을 처리하지 못했어요. 잠시 뒤 다시 해 주세요") // R172: 영어 사유가 화면에 나가지 않게
    private fun pd(s: HttpStatus, msg: String) = ProblemDetail.forStatusAndDetail(s, msg)
    // 내부 사유(키 이름·SQL·외부 응답)는 화면에 내보내지 않고 로그에만 종류를 남긴다
    @ExceptionHandler fun notReady(e: kr.teamlog.auth.NotReady) = pd(HttpStatus.SERVICE_UNAVAILABLE, e)
    // R178: 물어보기 등 정리 밖에서 답이 출력 한도에 걸리면 500 대신 안내
    @ExceptionHandler fun truncated(e: kr.teamlog.llm.AiTruncated) = pd(HttpStatus.SERVICE_UNAVAILABLE, "답이 너무 길어 끊겼어요. 질문을 좁혀서 다시 물어봐 주세요")
    @ExceptionHandler fun ai(e: kr.teamlog.llm.AiUnavailable) = pd(HttpStatus.SERVICE_UNAVAILABLE, "AI 정리를 지금 할 수 없어요. 잠시 뒤 다시 해 주세요").also { log.warn("AI 사용 불가: {}", e.message) }
    @ExceptionHandler fun remote(e: org.springframework.web.client.RestClientException) = pd(HttpStatus.BAD_GATEWAY, "연결한 서비스가 응답하지 않아요. 잠시 뒤 다시 해 주세요").also { log.warn("외부 호출 실패: {}", e.javaClass.simpleName) }
    @ExceptionHandler fun unreadable(e: org.springframework.http.converter.HttpMessageNotReadableException) = pd(HttpStatus.BAD_REQUEST, "보낸 내용의 형식이 잘못됐어요")
    @ExceptionHandler fun mismatch(e: org.springframework.beans.TypeMismatchException) = pd(HttpStatus.BAD_REQUEST, "주소나 값의 형식이 잘못됐어요")
    @ExceptionHandler fun tooBig(e: TooLarge) = pd(HttpStatus.CONTENT_TOO_LARGE, e)
    @ExceptionHandler fun stop(e: kr.teamlog.ingest.UploadStop) = pd(HttpStatus.UNPROCESSABLE_CONTENT, e).apply { setProperty("code", e.code); e.extra.forEach { (k, v) -> setProperty(k, v) } }
    @ExceptionHandler fun other(e: Exception): ProblemDetail {
        // 잘못된 JSON·없는 경로 등은 스프링이 정한 코드 그대로, 문장은 한국어로(R172: 스프링 영어 detail이 화면에 나가지 않게)
        if (e is org.springframework.web.ErrorResponse) return e.body.apply {
            detail = when (e.statusCode.value()) { 404 -> "찾는 화면이나 기록이 없어요"; 405, 415, 406 -> "지원하지 않는 요청이에요"; 400 -> "보낸 내용의 형식이 잘못됐어요"; else -> "요청을 처리하지 못했어요. 잠시 뒤 다시 해 주세요" }
        }
        // R123: DB 오류 메시지에는 대화 속 이름 같은 값이 들어갈 수 있어 종류만
        if (e is org.springframework.dao.DataAccessException) log.error("처리 못 한 DB 오류: {} ({})", e.javaClass.name, e.mostSpecificCause.javaClass.name)
        else log.error("처리 못 한 오류: {}", e.javaClass.name, e)
        return pd(HttpStatus.INTERNAL_SERVER_ERROR, "서버가 요청을 처리하지 못했어요. 잠시 뒤 다시 해 주세요")
    }
    @ExceptionHandler fun auth(e: Unauthenticated) = pd(HttpStatus.UNAUTHORIZED, e)
    @ExceptionHandler fun consent(e: kr.teamlog.auth.NeedConsent) = pd(HttpStatus.PRECONDITION_REQUIRED, e)
    @ExceptionHandler fun denied(e: AccessDenied) = pd(HttpStatus.FORBIDDEN, e)
    @ExceptionHandler fun bad(e: IllegalArgumentException) = pd(HttpStatus.BAD_REQUEST, e)
    @ExceptionHandler fun state(e: IllegalStateException) = pd(HttpStatus.CONFLICT, e)
}

class TooLarge : RuntimeException("올린 내용이 너무 커요(최대 10MB). 나눠서 올려 주세요")

/** 본문 크기 제한: 카톡 파일도 10MB면 충분하다. 길이를 밝히면 바로, 안 밝힌(chunked) 요청은 읽으면서 센다 */
@Component
class BodyLimit : org.springframework.web.filter.OncePerRequestFilter() {
    private val max = 10L * 1024 * 1024
    override fun doFilterInternal(req: HttpServletRequest, res: jakarta.servlet.http.HttpServletResponse, chain: jakarta.servlet.FilterChain) {
        if (req.contentLengthLong > 10L * 1024 * 1024) { res.status = 413; res.contentType = "application/problem+json;charset=UTF-8"; res.writer.write("""{"status":413,"detail":"올린 내용이 너무 커요(최대 10MB). 나눠서 올려 주세요"}"""); return }
        chain.doFilter(if (req.contentLengthLong >= 0) req else Counted(req, max), res)
    }
}

/** 읽은 바이트를 세다 max를 넘으면 TooLarge(413) */
private class Counted(req: HttpServletRequest, private val max: Long) : jakarta.servlet.http.HttpServletRequestWrapper(req) {
    private val stream by lazy {
        val inner = req.inputStream
        object : jakarta.servlet.ServletInputStream() {
            var n = 0L
            private fun add(k: Int) { if (k > 0) { n += k; if (n > max) throw TooLarge() } }
            override fun read(): Int = inner.read().also { if (it >= 0) add(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { add(it) }
            override fun isFinished() = inner.isFinished
            override fun isReady() = inner.isReady
            override fun setReadListener(l: jakarta.servlet.ReadListener) = inner.setReadListener(l)
        }
    }
    override fun getInputStream(): jakarta.servlet.ServletInputStream = stream
    override fun getReader() = java.io.BufferedReader(java.io.InputStreamReader(stream, characterEncoding ?: "UTF-8"))
}

/** 화면에 내보내는 팀원 모양(내부 사용자 id는 빼고): 승인 대기 목록에는 본인이 적은 이름, 팀원 목록에는 대화 속 이름 */
data class MemberView(val id: Long, val role: String, val chatName: String?, val writtenName: String, val joinedOn: LocalDate? = null, val requestedAt: java.time.LocalDateTime? = null)

data class NewTeam(val name: String, val creatorName: String, val endsOn: LocalDate)
data class Join(val writtenName: String)
data class Approve(val chatName: String)
data class Role(val organizer: Boolean)
data class EndsOn(val endsOn: LocalDate)
data class TeamName(val name: String)
data class Approvers(val anyone: Boolean)
data class Paste(val text: String, val date: LocalDate)
data class MeetingUpload(val text: String, val startedAt: LocalDateTime, val attendees: List<String> = emptyList(), val externals: List<String> = emptyList())
data class Confirm(val value: String, val expected: String? = null)
data class Expect(val expected: String? = null)
data class Done(val done: Boolean)
data class Assign(val memberId: Long?)
data class Due(val due: java.time.LocalDate? = null)
data class NewTodo(val task: String = "", val due: java.time.LocalDate? = null, val memberId: Long? = null)
data class Question(val question: String)
data class Channel(val kind: String, val channel: String)
data class NewDataRequest(val kind: String, val name: String, val contact: String, val teamHint: String = "", val chatName: String = "", val detail: String = "")
data class NewReport(val kind: String, val note: String = "")

@RestController
@RequestMapping("/api/teams")
class TeamApi(private val members: MembershipService, private val retention: RetentionService, private val plans: kr.teamlog.team.PlanService) {
    @PostMapping fun create(me: Me, @RequestBody b: NewTeam) = mapOf("id" to members.createTeam(b.name, me.userId, b.creatorName, b.endsOn))
    @PostMapping("/{t}/invite/reset") fun resetInvite(me: Me, @PathVariable t: Long) = mapOf("invite" to members.resetInvite(t, me.userId))
    @GetMapping fun mine(me: Me) = members.myTeams(me.userId)
    @GetMapping("/waiting") fun waiting(me: Me) = members.myWaiting(me.userId)
    @GetMapping("/{t}/members") fun list(me: Me, @PathVariable t: Long) = members.members(t, me.userId).map { MemberView(it.id, it.role, it.chatName, it.writtenName, it.joinedOn) }
    @GetMapping("/{t}/pending") fun pending(me: Me, @PathVariable t: Long) = members.pending(t, me.userId).map { MemberView(it.id, it.role, it.chatName, it.writtenName, requestedAt = it.requestedAt) }
    @GetMapping("/{t}/chat-names") fun chatNames(me: Me, @PathVariable t: Long) = members.chatNames(t, me.userId)
    @PostMapping("/{t}/members/{m}/approve") fun approve(me: Me, @PathVariable t: Long, @PathVariable m: Long, @RequestBody b: Approve) = members.approve(t, me.userId, m, b.chatName)
    @PostMapping("/{t}/members/{m}/reject") fun reject(me: Me, @PathVariable t: Long, @PathVariable m: Long) = members.reject(t, me.userId, m)
    @PostMapping("/{t}/members/{m}/remove") fun remove(me: Me, @PathVariable t: Long, @PathVariable m: Long) = members.remove(t, me.userId, m)
    @PutMapping("/{t}/members/{m}/role") fun role(me: Me, @PathVariable t: Long, @PathVariable m: Long, @RequestBody b: Role) = members.setRole(t, me.userId, m, b.organizer)
    @PostMapping("/{t}/leave") fun leave(me: Me, @PathVariable t: Long) = members.leave(t, me.userId)
    @GetMapping("/{t}/plan") fun plan(me: Me, @PathVariable t: Long) = plans.plan(t, me.userId)
    @GetMapping("/{t}/deletion") fun deletion(me: Me, @PathVariable t: Long) = mapOf("at" to members.deletionScheduledAt(t, me.userId))
    @PostMapping("/{t}/deletion") fun schedule(me: Me, @PathVariable t: Long) = mapOf("at" to members.scheduleDeletion(t, me.userId))
    @DeleteMapping("/{t}/deletion") fun cancel(me: Me, @PathVariable t: Long) = members.cancelDeletion(t, me.userId)
    /** A6: 정리 담당이 단톡 고지 메시지를 복사했다. 처음 한 번만 기록(대화 올리기는 6시간 뒤부터) */
    @PostMapping("/{t}/noticed") fun noticed(me: Me, @PathVariable t: Long) = members.noticed(t, me.userId)
    /** D1 팀 정보: 정리 담당이 팀 이름을 바꾼다 */
    @PutMapping("/{t}/approvers") fun approvers(me: Me, @PathVariable t: Long, @RequestBody b: Approvers) = members.setAnyoneApproves(t, me.userId, b.anyone)
    @PutMapping("/{t}/name") fun rename(me: Me, @PathVariable t: Long, @RequestBody b: TeamName) = members.rename(t, me.userId, b.name)
    @PutMapping("/{t}/ends-on") fun endsOn(me: Me, @PathVariable t: Long, @RequestBody b: EndsOn) = retention.setEndsOn(t, me.userId, b.endsOn)
    // 지금 끝내기: 어제를 서버(KST) 날짜로 정한다(기기 시계가 틀려도 보관 기간이 맞게)
    @PostMapping("/{t}/end") fun end(me: Me, @PathVariable t: Long) = retention.endNow(t, me.userId)
}

@RestController
@RequestMapping("/api/teams/{t}")
class IngestApi(private val ingest: IngestService) {
    /** 카톡 내보내기 파일: 화면이 파일을 텍스트로 읽어 본문으로 보낸다 */
    // consent: 화면이 보여 준 동의 문구 버전(UPLOAD_CONSENT). 없거나 다르면 받지 않는다
    @PostMapping("/uploads/kakao", consumes = ["text/plain"]) fun kakao(
        me: Me, @PathVariable t: Long, @RequestParam(required = false) consent: String?, @RequestBody text: String,
        @RequestParam(defaultValue = "false") gap: Boolean, @RequestParam(defaultValue = "false") other: Boolean,
    ) = ingest.consented(t, me.userId, consent, chat = true) { ingest.uploadKakao(t, me.userId, text, gap, other) }
    @GetMapping("/gaps") fun gaps(me: Me, @PathVariable t: Long) = ingest.gaps(t, me.userId)
    @PostMapping("/uploads/paste") fun paste(me: Me, @PathVariable t: Long, @RequestParam(required = false) consent: String?, @RequestBody b: Paste) =
        ingest.consented(t, me.userId, consent, chat = true) { ingest.uploadPaste(t, me.userId, b.text, b.date) }
    @PostMapping("/uploads/meeting") fun meeting(me: Me, @PathVariable t: Long, @RequestParam(required = false) consent: String?, @RequestBody b: MeetingUpload) =
        ingest.consented(t, me.userId, consent, chat = false) { ingest.uploadMeeting(t, me.userId, b.text, b.startedAt, b.attendees, b.externals) }
    @PostMapping("/opt-out") fun optOut(me: Me, @PathVariable t: Long) = ingest.optOut(t, me.userId)
    @GetMapping("/opt-out") fun optOutPreview(me: Me, @PathVariable t: Long) = ingest.optOutPreview(t, me.userId)
    @GetMapping("/sources/kakao") fun kakaoUntil(me: Me, @PathVariable t: Long) = mapOf("until" to ingest.kakaoUntil(t, me.userId))
    @GetMapping("/sources") fun sources(me: Me, @PathVariable t: Long) = ingest.sources(t, me.userId)
    @GetMapping("/sources/until") fun coveredUntil(me: Me, @PathVariable t: Long) = mapOf("coveredUntil" to ingest.coveredUntil(t, me.userId))
    @GetMapping("/accounts/unlinked") fun unlinked(me: Me, @PathVariable t: Long) = ingest.unlinkedAccounts(t, me.userId).map { mapOf("account" to it.first, "name" to it.second) }
    @PostMapping("/accounts/{account}/link") fun link(me: Me, @PathVariable t: Long, @PathVariable account: String, @RequestParam(required = false) member: Long?) =
        ingest.linkAccount(t, me.userId, account, member)
    @GetMapping("/accounts/linked") fun linked(me: Me, @PathVariable t: Long) = ingest.linkedAccounts(t, me.userId)
    @DeleteMapping("/accounts/{account}/link") fun unlink(me: Me, @PathVariable t: Long, @PathVariable account: String) = ingest.unlinkAccount(t, me.userId, account)
    @GetMapping("/channels") fun channels(me: Me, @PathVariable t: Long) = ingest.channels(t, me.userId).map { Channel(it.first, it.second) }
    @PostMapping("/channels") fun connect(me: Me, @PathVariable t: Long, @RequestBody b: Channel) = ingest.connectChannel(t, me.userId, b.kind, b.channel)
    @DeleteMapping("/channels/{kind}/{channel}") fun disconnect(me: Me, @PathVariable t: Long, @PathVariable kind: String, @PathVariable channel: String) =
        ingest.disconnectChannel(t, me.userId, kind, channel)
}

@RestController
@RequestMapping("/api/teams/{t}")
class LedgerApi(private val ledger: LedgerService, private val jobs: kr.teamlog.ledger.SummarizeJobs, private val board: BoardService, private val ask: AskService, private val reports: kr.teamlog.ledger.ReportService,
                private val ingest: IngestService, private val tx: org.springframework.transaction.support.TransactionTemplate) {
    /** B18 메시지 1개로 결정 기록: 메시지를 근거로 넣고 정리와 같은 길로 반영(새 값은 확인 필요, 확정된 결정이면 후보) */
    @PostMapping("/notes") fun note(me: Me, @PathVariable t: Long, @RequestParam(required = false) consent: String?, @RequestBody b: NewNote): Map<String, Any?> {
        val topic = b.topic.trim(); val value = b.value.trim()
        require(topic.length in 1..100 && kr.teamlog.ledger.normTopic(topic).isNotEmpty()) { "어떤 결정인지 적어 주세요" }
        require(value.length in 1..200) { "바뀐 내용은 1~200자로 적어 주세요" }
        // R70: 확인 값·할 일과 같은 기준(제어·서식·줄 구분 문자 거절). 장부와 물어보기 프롬프트를 깨지 못하게
        require(kr.teamlog.ledger.cleanText(topic) && kr.teamlog.ledger.cleanText(value)) { "보이지 않는 글자나 줄바꿈은 빼고 적어 주세요" }
        // 메시지 넣기와 반영을 한 트랜잭션으로(반영이 실패하면 메시지도 남기지 않는다)
        // 반영 결과는 팀 잠금이 걸린 이 트랜잭션 안에서 정한다(뒤이은 요청이 같은 결정을 바꿔도 이 요청의 결과는 그대로)
        return tx.execute {
            // 단톡 메시지를 붙여 넣는 것이라 대화 올리기와 같은 동의·단톡 고지 6시간을 받는다
            ingest.requireConsent(t, me.userId, consent, chat = true)
            val mine = { ledger.decisions(t, me.userId).firstOrNull { kr.teamlog.ledger.normTopic(it.topic) == kr.teamlog.ledger.normTopic(topic) } }
            val before = mine()?.let { it.value to it.proposed }
            val key = ingest.note(t, me.userId, b.author, b.text, b.at, consent)
            ledger.apply(t, kr.teamlog.extract.Extraction(listOf(kr.teamlog.extract.Decision(topic, value, evidence = listOf(key)))), listOf(key), me.userId)
            val d = mine()
            // 새 결정이 생겼거나 값·후보가 바뀌었거나 이미 그 값이면 반영된 것. 더 늦게 말한 값이 있어 그대로면 근거로만 붙은 것
            val applied = d != null && (before == null || before != (d.value to d.proposed) || d.value == value)
            mapOf("id" to d?.id, "applied" to applied)
        }!!
    }

    @PostMapping("/decisions/{d}/reports") fun report(me: Me, @PathVariable t: Long, @PathVariable d: Long, @RequestBody b: NewReport) = reports.report(t, me.userId, d, b.kind, b.note)
    @GetMapping("/reports") fun openReports(me: Me, @PathVariable t: Long) = reports.open(t, me.userId)
    @PostMapping("/reports/{r}/resolve") fun resolve(me: Me, @PathVariable t: Long, @PathVariable r: Long) = reports.resolve(t, me.userId, r)
    @PostMapping("/summarize") fun summarize(me: Me, @PathVariable t: Long) = jobs.start(t, me.userId)
    @GetMapping("/summarize") fun summarizing(me: Me, @PathVariable t: Long) = jobs.latest(t, me.userId) ?: emptyMap<String, Any?>()
    @GetMapping("/decisions") fun decisions(me: Me, @PathVariable t: Long) = ledger.decisions(t, me.userId)
    /** D9 결정 장부 내보내기: 결정(바뀐 과정 포함)과 할 일을 마크다운 한 파일로 */
    @GetMapping("/export") fun export(me: Me, @PathVariable t: Long): org.springframework.http.ResponseEntity<String> {
        val label = mapOf("CONFIRMED" to "확인됨", "AI_CONFIDENT" to "AI 정리", "NEEDS_CHECK" to "확인 필요")
        val md = buildString {
            appendLine("# 결정 장부").appendLine()
            appendLine("## 결정")
            for (d in ledger.decisions(t, me.userId)) {
                appendLine("- ${md(d.topic)}: ${md(d.value)} (${label[d.status] ?: d.status})")
                if (d.history.size > 1) appendLine("  - 바뀐 과정: ${d.history.joinToString(" → ") { md(it) }}")
            }
            appendLine().appendLine("## 할 일")
            for (x in board.board(t, me.userId)) {
                val who = listOfNotNull(if (x.ownerLeft) "나간 팀원" else x.ownerName, x.due?.toString(), if (x.recheck && !x.done) "다시 확인" else null).joinToString(", ") // R169: 인쇄본과 같게
                appendLine("- [${if (x.done) "x" else " "}] ${md(x.task)}${if (who.isEmpty()) "" else " (${md(who)})"}")
            }
        }
        return org.springframework.http.ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"teamlog-$t.md\"")
            .header("X-Content-Type-Options", "nosniff").header("Cache-Control", "no-store")
            .contentType(org.springframework.http.MediaType("text", "markdown", Charsets.UTF_8)).body(md)
    }
    @GetMapping("/decisions/{d}/evidence") fun evidence(me: Me, @PathVariable t: Long, @PathVariable d: Long) = ledger.evidence(t, me.userId, d)
    @PostMapping("/decisions/{d}/confirm") fun confirm(me: Me, @PathVariable t: Long, @PathVariable d: Long, @RequestBody b: Confirm) = ledger.confirm(t, me.userId, d, b.value, b.expected)
    @PostMapping("/decisions/{d}/dismiss") fun dismiss(me: Me, @PathVariable t: Long, @PathVariable d: Long, @RequestBody(required = false) b: Expect?) = ledger.dismiss(t, me.userId, d, b?.expected)
    @PostMapping("/decisions/{d}/reopen") fun reopen(me: Me, @PathVariable t: Long, @PathVariable d: Long, @RequestBody(required = false) b: Expect?) = ledger.reopen(t, me.userId, d, b?.expected)
    @PostMapping("/decisions/{d}/unconfirm") fun unconfirm(me: Me, @PathVariable t: Long, @PathVariable d: Long, @RequestBody(required = false) b: Expect?) = ledger.unconfirm(t, me.userId, d, b?.expected)
    @GetMapping("/board") fun board(me: Me, @PathVariable t: Long, @RequestParam(defaultValue = "false") mine: Boolean) = board.board(t, me.userId, mine)
    @PutMapping("/todos/{id}/done") fun done(me: Me, @PathVariable t: Long, @PathVariable id: Long, @RequestBody b: Done) = board.setDone(t, me.userId, id, b.done)
    @PutMapping("/todos/{id}/due") fun due(me: Me, @PathVariable t: Long, @PathVariable id: Long, @RequestBody b: Due) = board.setDue(t, me.userId, id, b.due)
    @PostMapping("/todos") fun addTodo(me: Me, @PathVariable t: Long, @RequestBody b: NewTodo) = mapOf("id" to board.add(t, me.userId, b.task, b.due, b.memberId))
    @PostMapping("/todos/{id}/claim") fun claim(me: Me, @PathVariable t: Long, @PathVariable id: Long) = board.claim(t, me.userId, id)
    @PostMapping("/todos/{id}/release") fun release(me: Me, @PathVariable t: Long, @PathVariable id: Long) = board.release(t, me.userId, id)
    @PutMapping("/todos/{id}/owner") fun assign(me: Me, @PathVariable t: Long, @PathVariable id: Long, @RequestBody b: Assign) = board.assign(t, me.userId, id, b.memberId)
    @PostMapping("/ask") fun ask(me: Me, @PathVariable t: Long, @RequestBody b: Question) = ask.ask(t, me.userId, b.question)
}

/** 가입 없이 쓰는 열람·삭제 요청(로그인 없음) */
@RestController
class DataRequestApi(private val requests: kr.teamlog.team.DataRequestService) {
    @PostMapping("/api/data-requests") fun submit(@RequestBody b: NewDataRequest, req: jakarta.servlet.http.HttpServletRequest) =
        mapOf("dueOn" to requests.submit(b.kind, b.name, b.contact, b.teamHint, b.chatName, b.detail, req.remoteAddr ?: ""))
}

data class EmailStart(val email: String)
data class EmailVerify(val email: String, val code: String)

@RestController
@RequestMapping("/api/auth")
class AuthApi(
    private val auth: kr.teamlog.auth.AuthService,
    private val members: kr.teamlog.team.MembershipService,
    @Value("\${KAKAO_REST_KEY:}") private val kakaoKey: String,
    @Value("\${teamlog.base-url:http://localhost:8080}") private val baseUrl: String,
    @Value("\${teamlog.web-url:/}") private val webUrl: String,
    @Value("\${teamlog.cookie-secure:true}") private val secure: Boolean,
) {
    private val callback get() = "$baseUrl/api/auth/kakao/callback"

    private fun cookie(name: String, value: String, age: java.time.Duration) =
        org.springframework.http.ResponseCookie.from(name, value).httpOnly(true).secure(secure).sameSite("Lax").path("/").maxAge(age).build().toString()

    private fun loggedIn(token: String) = org.springframework.http.ResponseEntity.ok()
        .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie(SESSION_COOKIE, token, java.time.Duration.ofDays(30))).body(mapOf("ok" to true))

    @GetMapping("/me") fun me(me: Me) = auth.account(me.userId).let { mapOf("id" to me.userId, "name" to it.name, "email" to it.email, "kakao" to it.kakao, "marketing" to it.marketing, "agreed" to it.agreed) }
    @PostMapping("/consent") fun consent(me: Me, @RequestBody b: Consent) = auth.consent(me.userId, b.age14, b.terms, b.privacy, b.overseas, b.marketing)
    @PutMapping("/marketing") fun marketing(me: Me, @RequestBody b: Marketing) = auth.setMarketing(me.userId, b.on)
    @GetMapping("/withdraw") fun withdrawBlockers(me: Me) = mapOf("blockers" to members.withdrawBlockers(me.userId))
    @GetMapping("/chat-teams") fun chatTeams(me: Me) = members.chatTeams(me.userId)
    @PostMapping("/withdraw") fun withdraw(me: Me): org.springframework.http.ResponseEntity<Void> {
        auth.withdraw(me.userId)
        return org.springframework.http.ResponseEntity.noContent().header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie(SESSION_COOKIE, "", java.time.Duration.ZERO)).build()
    }
    @PostMapping("/email/start") fun start(@RequestBody b: EmailStart, req: HttpServletRequest) = auth.startEmail(b.email, req.remoteAddr ?: "")
    @PostMapping("/email/verify") fun verify(@RequestBody b: EmailVerify, req: jakarta.servlet.http.HttpServletRequest,
                                             @CookieValue(SESSION_COOKIE, required = false) old: String?) =
        loggedIn(auth.verifyEmail(b.email, b.code, req.remoteAddr ?: "").also { old?.let(auth::logout) }) // R87: 같은 브라우저의 이전 세션은 지운다

    /** 카카오 로그인 화면으로. 돌아올 때 맞춰 볼 state를 쿠키에 둔다 */
    @GetMapping("/kakao") fun kakao(@RequestParam(required = false) next: String?): org.springframework.http.ResponseEntity<Void> {
        val back = safeNext(next) // R140: 돌아올 곳을 쿠키에도(인앱 브라우저·앱 전환으로 sessionStorage가 비어도 초대 링크로)
        if (kakaoKey.isBlank()) return backToLogin("off", back) // 화면 이동이라 JSON 오류 대신 로그인 화면 한 줄 안내
        val state = auth.state()
        val url = org.springframework.web.util.UriComponentsBuilder.fromUriString("https://kauth.kakao.com/oauth/authorize")
            .queryParam("response_type", "code").queryParam("client_id", kakaoKey).queryParam("redirect_uri", callback).queryParam("state", state).encode().build().toUri()
        return org.springframework.http.ResponseEntity.status(302).location(url)
            .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie("tl_oauth_state", state, java.time.Duration.ofMinutes(10)))
            .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie("tl_oauth_next", back ?: "", if (back == null) java.time.Duration.ZERO else java.time.Duration.ofMinutes(10))).build()
    }

    @GetMapping("/kakao/callback") fun kakaoBack(@RequestParam(required = false) code: String?, @RequestParam(required = false) state: String?, @RequestParam(required = false) error: String?,
                                                 @CookieValue("tl_oauth_state", required = false) expected: String?,
                                                 @CookieValue("tl_oauth_next", required = false) nextCookie: String?,
                                                 @CookieValue(SESSION_COOKIE, required = false) old: String?): org.springframework.http.ResponseEntity<Void> {
        // 카카오 화면에서 취소하면 code 없이 error만 온다: 오류 화면 대신 로그인으로 돌려보내 한 줄 안내(A2)
        val back = safeNext(nextCookie)
        if (code == null || state == null) return backToLogin(if (error == "access_denied") "cancel" else "fail", back)
        // state가 안 맞거나 카카오가 거절해도 오류 JSON 대신 로그인 화면으로(R76)
        if (expected == null || !java.security.MessageDigest.isEqual(expected.toByteArray(), state.toByteArray())) return backToLogin("fail", back)
        val token = try { auth.kakaoLogin(code, callback) } catch (e: RuntimeException) { return backToLogin("fail", back) } // 코드 만료·카카오 연결 실패(RestClientException)도
        old?.let(auth::logout)
        return org.springframework.http.ResponseEntity.status(302).location(java.net.URI.create(if (back == null) webUrl else webUrl.trimEnd('/') + back))
            .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie(SESSION_COOKIE, token, java.time.Duration.ofDays(30)))
            .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie("tl_oauth_state", "", java.time.Duration.ZERO))
            .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie("tl_oauth_next", "", java.time.Duration.ZERO)).build()
    }

    /** R140: 이 사이트 안의 경로만(//다른곳, 스킴, 이상한 글자 없이) */
    private fun safeNext(s: String?): String? = s?.takeIf { it.length <= 200 && Regex("^/(?![/\\\\])[A-Za-z0-9/_\\-.?=&%]*$").matches(it) }

    private fun backToLogin(why: String, back: String? = null) = org.springframework.http.ResponseEntity.status(302)
        .location(java.net.URI.create(webUrl.trimEnd('/') + "/login?kakao=$why" + (back?.let { "&next=" + java.net.URLEncoder.encode(it, Charsets.UTF_8) } ?: "")))
        .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie("tl_oauth_state", "", java.time.Duration.ZERO))
        .header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie("tl_oauth_next", "", java.time.Duration.ZERO)).build<Void>()

    @PostMapping("/logout") fun logout(@CookieValue(SESSION_COOKIE, required = false) token: String?): org.springframework.http.ResponseEntity<Void> {
        token?.let { auth.logout(it) }
        return org.springframework.http.ResponseEntity.noContent().header(org.springframework.http.HttpHeaders.SET_COOKIE, cookie(SESSION_COOKIE, "", java.time.Duration.ZERO)).build()
    }
}

@RestController
class SlackApiRoutes(
    private val slack: kr.teamlog.ingest.SlackInstallService,
    private val auth: kr.teamlog.auth.AuthService,
    @Value("\${teamlog.web-url:/}") private val webUrl: String,
) {
    @PostMapping("/api/teams/{t}/slack/install") fun install(me: Me, @PathVariable t: Long) = mapOf("url" to slack.installUrl(t, me.userId))
    @GetMapping("/api/teams/{t}/slack") fun workspace(me: Me, @PathVariable t: Long) = mapOf("workspace" to slack.workspace(t, me.userId))
    @DeleteMapping("/api/teams/{t}/slack") fun uninstall(me: Me, @PathVariable t: Long) = slack.uninstall(t, me.userId)
    @PostMapping("/api/teams/{t}/channels/SLACK/{channel}/sync") fun syncSlack(me: Me, @PathVariable t: Long, @PathVariable channel: String, @RequestParam(required = false) consent: String?) = slack.syncSlack(t, me.userId, channel, consent)
    @PostMapping("/api/teams/{t}/channels/DISCORD/{channel}/sync") fun syncDiscord(me: Me, @PathVariable t: Long, @PathVariable channel: String, @RequestParam(required = false) consent: String?) = slack.syncDiscord(t, me.userId, channel, consent)

    @GetMapping("/api/teams/{t}/discord") fun discordState(me: Me, @PathVariable t: Long) = mapOf("connected" to slack.discordConnected(t, me.userId))
    @DeleteMapping("/api/teams/{t}/discord") fun discordUninstall(me: Me, @PathVariable t: Long) = slack.discordUninstall(t, me.userId)
    @PostMapping("/api/teams/{t}/discord/install") fun discordInstall(me: Me, @PathVariable t: Long) = mapOf("url" to slack.discordInstallUrl(t, me.userId))

    private fun go(url: String) = org.springframework.http.ResponseEntity.status(302).location(java.net.URI.create(url)).build<Void>()

    /** 설치 화면에서 돌아옴: 설치를 시작한 사람이 로그인한 브라우저여야 한다. 끝나면(실패도) 화면으로 돌려보낸다 */
    private fun back(kind: String, code: String?, state: String, error: String?, session: String?, finish: (String, String, Long?) -> Long): org.springframework.http.ResponseEntity<Void> {
        val base = webUrl.trimEnd('/')
        if (code == null || error != null) return go("$base/start?$kind=cancel")
        return runCatching { finish(code, state, session?.let { auth.userOf(it) }) }
            .fold({ go("$base/teams/$it/team?s=import&$kind=ok") }, { go("$base/start?$kind=fail") })
    }

    @GetMapping("/api/slack/callback") fun slackBack(@RequestParam(required = false) code: String?, @RequestParam state: String, @RequestParam(required = false) error: String?,
                                                     @CookieValue(SESSION_COOKIE, required = false) session: String?) = back("slack", code, state, error, session, slack::finish)
    @GetMapping("/api/discord/callback") fun discordBack(@RequestParam(required = false) code: String?, @RequestParam state: String, @RequestParam(required = false) error: String?,
                                                         @CookieValue(SESSION_COOKIE, required = false) session: String?) = back("discord", code, state, error, session, slack::discordFinish)
}

data class Consent(val age14: Boolean = false, val terms: Boolean = false, val privacy: Boolean = false, val overseas: Boolean = false, val marketing: Boolean = false)
data class Marketing(val on: Boolean = false)

data class Seen(val upTo: Long = 0)
data class PushPrefsIn(val off: List<String> = emptyList(), val quiet: Boolean = true)
data class Muted(val muted: Boolean = false)
data class PushKeys(val p256dh: String = "", val auth: String = "")
data class PushSub(val endpoint: String = "", val keys: PushKeys = PushKeys())
data class NewNote(val text: String = "", val author: String = "", val topic: String = "", val value: String = "", val at: java.time.LocalDateTime? = null)

@RestController
@RequestMapping("/api/notices")
class NoticeApi(private val notices: kr.teamlog.notice.NoticeService, private val push: kr.teamlog.notice.PushService) {
    // P2·P6 푸시: 설정(끈 종류·조용한 시간·팀별), 기기 구독
    @GetMapping("/push") fun pushPrefs(me: Me) = push.prefs(me.userId)
    @PutMapping("/push") @ResponseStatus(HttpStatus.NO_CONTENT) fun setPush(me: Me, @RequestBody b: PushPrefsIn) = push.setPrefs(me.userId, b.off, b.quiet)
    @PutMapping("/push/teams/{t}") @ResponseStatus(HttpStatus.NO_CONTENT) fun mute(me: Me, @PathVariable t: Long, @RequestBody b: Muted) = push.mute(t, me.userId, b.muted)
    @PostMapping("/push/subscribe") @ResponseStatus(HttpStatus.NO_CONTENT) fun subscribe(me: Me, @RequestBody b: PushSub) = push.subscribe(me.userId, b.endpoint, b.keys.p256dh, b.keys.auth)
    @PostMapping("/push/status") fun pushStatus(me: Me, @RequestBody b: PushSub) = mapOf("registered" to push.registered(me.userId, b.endpoint))
    @PostMapping("/push/unsubscribe") @ResponseStatus(HttpStatus.NO_CONTENT) fun unsubscribe(me: Me, @RequestBody b: PushSub) = push.unsubscribe(me.userId, b.endpoint)
    @GetMapping fun list(me: Me) = notices.list(me.userId)
    @GetMapping("/unread") fun unread(me: Me) = mapOf("count" to notices.unread(me.userId))
    @PostMapping("/seen") @ResponseStatus(HttpStatus.NO_CONTENT) fun seen(me: Me, @RequestBody b: Seen) = notices.seen(me.userId, b.upTo)
}

/** 내보내기 마크다운: 대화에서 온 글자가 링크·이미지·제목·목록으로 바뀌지 않게 서식 문자를 풀고 줄바꿈은 공백으로 */
fun md(s: String): String = s.replace(Regex("[\\r\\n]+"), " ").replace(Regex("([\\\\`*_\\[\\]!<>])"), "\\\\$1")

/** 참여 링크(/join/{토큰}): 미리 보기는 로그인 없이, 요청·상태·취소는 로그인 뒤 */
@RestController
@RequestMapping("/api/invites/{token}")
class InviteApi(private val members: MembershipService) {
    @GetMapping fun preview(@PathVariable token: String) = members.invite(token)
    @GetMapping("/me") fun mine(me: Me, @PathVariable token: String) = members.myRequest(token, me.userId)
    @PostMapping("/join") fun join(me: Me, @PathVariable token: String, @RequestBody b: Join) = members.joinByInvite(token, me.userId, b.writtenName)
    @PostMapping("/cancel") fun cancel(me: Me, @PathVariable token: String) = members.cancelRequest(token, me.userId)
}
