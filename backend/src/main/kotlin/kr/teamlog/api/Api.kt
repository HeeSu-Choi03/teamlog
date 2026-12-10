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

/** 요청한 사람(app_user.id). 컨트롤러 인자로 받는다 */
data class Me(val userId: Long)

class Unauthenticated : RuntimeException("로그인이 필요해요")

/**
 * 현재 사용자 고르기. 로그인 방식이 정해지면 이 클래스만 바꾼다.
 * ponytail: 지금은 개발 설정(teamlog.dev-auth=true)에서만 X-Dev-User 헤더를 믿는다. 운영에서는 항상 401
 */
@Component
class MeResolver(@Value("\${teamlog.dev-auth:false}") private val devAuth: Boolean) : HandlerMethodArgumentResolver, WebMvcConfigurer {
    override fun supportsParameter(p: MethodParameter) = p.parameterType == Me::class.java
    override fun resolveArgument(p: MethodParameter, m: ModelAndViewContainer?, req: NativeWebRequest, b: WebDataBinderFactory?): Me {
        if (!devAuth) throw Unauthenticated()
        val id = (req.nativeRequest as HttpServletRequest).getHeader("X-Dev-User")?.toLongOrNull() ?: throw Unauthenticated()
        return Me(id)
    }
    override fun addArgumentResolvers(r: MutableList<HandlerMethodArgumentResolver>) { r += this }
}

/** 오류를 상태 코드로: 권한 403, 로그인 401, 잘못된 입력 400, 지금 상태로 안 됨 409. 메시지는 화면에 그대로 보여 줄 한국어 문장 */
@RestControllerAdvice
class Errors {
    private fun pd(s: HttpStatus, e: Exception) = ProblemDetail.forStatusAndDetail(s, e.message ?: s.reasonPhrase)
    @ExceptionHandler fun auth(e: Unauthenticated) = pd(HttpStatus.UNAUTHORIZED, e)
    @ExceptionHandler fun denied(e: AccessDenied) = pd(HttpStatus.FORBIDDEN, e)
    @ExceptionHandler fun bad(e: IllegalArgumentException) = pd(HttpStatus.BAD_REQUEST, e)
    @ExceptionHandler fun state(e: IllegalStateException) = pd(HttpStatus.CONFLICT, e)
}

data class NewTeam(val name: String, val creatorName: String, val endsOn: LocalDate)
data class Join(val writtenName: String)
data class Approve(val chatName: String)
data class Role(val organizer: Boolean)
data class EndsOn(val endsOn: LocalDate)
data class Paste(val text: String, val date: LocalDate)
data class MeetingUpload(val text: String, val startedAt: LocalDateTime, val attendees: List<String> = emptyList(), val externals: List<String> = emptyList())
data class Confirm(val value: String)
data class Done(val done: Boolean)
data class Assign(val memberId: Long?)
data class Question(val question: String)
data class Channel(val kind: String, val channel: String)

@RestController
@RequestMapping("/api/teams")
class TeamApi(private val members: MembershipService, private val retention: RetentionService) {
    @PostMapping fun create(me: Me, @RequestBody b: NewTeam) = mapOf("id" to members.createTeam(b.name, me.userId, b.creatorName, b.endsOn))
    @PostMapping("/{t}/join") fun join(me: Me, @PathVariable t: Long, @RequestBody b: Join) = members.requestJoin(t, me.userId, b.writtenName)
    @GetMapping("/{t}/members") fun list(me: Me, @PathVariable t: Long) = members.members(t, me.userId)
    @GetMapping("/{t}/pending") fun pending(me: Me, @PathVariable t: Long) = members.pending(t, me.userId)
    @PostMapping("/{t}/members/{m}/approve") fun approve(me: Me, @PathVariable t: Long, @PathVariable m: Long, @RequestBody b: Approve) = members.approve(t, me.userId, m, b.chatName)
    @PostMapping("/{t}/members/{m}/reject") fun reject(me: Me, @PathVariable t: Long, @PathVariable m: Long) = members.reject(t, me.userId, m)
    @PostMapping("/{t}/members/{m}/remove") fun remove(me: Me, @PathVariable t: Long, @PathVariable m: Long) = members.remove(t, me.userId, m)
    @PutMapping("/{t}/members/{m}/role") fun role(me: Me, @PathVariable t: Long, @PathVariable m: Long, @RequestBody b: Role) = members.setRole(t, me.userId, m, b.organizer)
    @PostMapping("/{t}/leave") fun leave(me: Me, @PathVariable t: Long) = members.leave(t, me.userId)
    @GetMapping("/{t}/deletion") fun deletion(me: Me, @PathVariable t: Long) = mapOf("at" to members.deletionScheduledAt(t, me.userId))
    @PostMapping("/{t}/deletion") fun schedule(me: Me, @PathVariable t: Long) = mapOf("at" to members.scheduleDeletion(t, me.userId))
    @DeleteMapping("/{t}/deletion") fun cancel(me: Me, @PathVariable t: Long) = members.cancelDeletion(t, me.userId)
    @PutMapping("/{t}/ends-on") fun endsOn(me: Me, @PathVariable t: Long, @RequestBody b: EndsOn) = retention.setEndsOn(t, me.userId, b.endsOn)
}

@RestController
@RequestMapping("/api/teams/{t}")
class IngestApi(private val ingest: IngestService) {
    /** 카톡 내보내기 파일: 화면이 파일을 텍스트로 읽어 본문으로 보낸다 */
    @PostMapping("/uploads/kakao", consumes = ["text/plain"]) fun kakao(me: Me, @PathVariable t: Long, @RequestBody text: String) = ingest.uploadKakao(t, me.userId, text)
    @PostMapping("/uploads/paste") fun paste(me: Me, @PathVariable t: Long, @RequestBody b: Paste) = ingest.uploadPaste(t, me.userId, b.text, b.date)
    @PostMapping("/uploads/meeting") fun meeting(me: Me, @PathVariable t: Long, @RequestBody b: MeetingUpload) =
        ingest.uploadMeeting(t, me.userId, b.text, b.startedAt, b.attendees, b.externals)
    @PostMapping("/opt-out") fun optOut(me: Me, @PathVariable t: Long) = ingest.optOut(t, me.userId)
    @GetMapping("/channels") fun channels(me: Me, @PathVariable t: Long) = ingest.channels(t, me.userId).map { Channel(it.first, it.second) }
    @PostMapping("/channels") fun connect(me: Me, @PathVariable t: Long, @RequestBody b: Channel) = ingest.connectChannel(t, me.userId, b.kind, b.channel)
    @DeleteMapping("/channels/{kind}/{channel}") fun disconnect(me: Me, @PathVariable t: Long, @PathVariable kind: String, @PathVariable channel: String) =
        ingest.disconnectChannel(t, me.userId, kind, channel)
}

@RestController
@RequestMapping("/api/teams/{t}")
class LedgerApi(private val ledger: LedgerService, private val board: BoardService, private val ask: AskService) {
    @PostMapping("/summarize") fun summarize(me: Me, @PathVariable t: Long) = ledger.summarize(t, me.userId)
    @GetMapping("/decisions") fun decisions(me: Me, @PathVariable t: Long) = ledger.decisions(t, me.userId)
    @PostMapping("/decisions/{d}/confirm") fun confirm(me: Me, @PathVariable t: Long, @PathVariable d: Long, @RequestBody b: Confirm) = ledger.confirm(t, me.userId, d, b.value)
    @PostMapping("/decisions/{d}/unconfirm") fun unconfirm(me: Me, @PathVariable t: Long, @PathVariable d: Long) = ledger.unconfirm(t, me.userId, d)
    @GetMapping("/board") fun board(me: Me, @PathVariable t: Long, @RequestParam(defaultValue = "false") mine: Boolean) = board.board(t, me.userId, mine)
    @PutMapping("/todos/{id}/done") fun done(me: Me, @PathVariable t: Long, @PathVariable id: Long, @RequestBody b: Done) = board.setDone(t, me.userId, id, b.done)
    @PostMapping("/todos/{id}/claim") fun claim(me: Me, @PathVariable t: Long, @PathVariable id: Long) = board.claim(t, me.userId, id)
    @PutMapping("/todos/{id}/owner") fun assign(me: Me, @PathVariable t: Long, @PathVariable id: Long, @RequestBody b: Assign) = board.assign(t, me.userId, id, b.memberId)
    @PostMapping("/ask") fun ask(me: Me, @PathVariable t: Long, @RequestBody b: Question) = ask.ask(t, me.userId, b.question)
}
