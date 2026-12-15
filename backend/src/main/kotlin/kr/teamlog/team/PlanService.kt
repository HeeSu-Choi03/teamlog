package kr.teamlog.team

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service

data class Plan(val plan: String, val used: Int, val freeLimit: Int, val price: Int, val billing: Boolean)

/**
 * 요금(임시 결정, docs/decisions.md): 무료 올리기 3회, 팀당 한 번 4,900원.
 * teamlog.billing=false(기본, 무료 베타)면 횟수를 세기만 하고 막지 않는다
 */
@Service
class PlanService(private val db: JdbcClient, private val members: MembershipService, @Value("\${teamlog.billing:false}") private val billing: Boolean) {
    companion object { const val FREE_UPLOADS = 3; const val PRICE = 4900 }

    private fun used(teamId: Long) = db.sql("select count(*) from source where team_id = ? and kind <> 'NOTE'").param(teamId).query(Long::class.java).single().toInt()

    fun plan(teamId: Long, userId: Long): Plan {
        members.requireApproved(teamId, userId)
        val p = db.sql("select plan from team where id = ?").param(teamId).query(String::class.java).single()
        return Plan(p, used(teamId), FREE_UPLOADS, PRICE, billing)
    }

    /** 올리기 직전(팀 잠금 안에서) 부른다 */
    /** pending: 이미 넣은(아직 확정 전) 이번 출처 수 — 세는 데서 뺀다 */
    fun requireCanUpload(teamId: Long, pending: Int = 0) {
        if (!billing) return
        val p = db.sql("select plan from team where id = ?").param(teamId).query(String::class.java).single()
        check(p == "PAID" || used(teamId) - pending < FREE_UPLOADS) { "무료로 올릴 수 있는 ${FREE_UPLOADS}번을 다 썼어요. 결제하면 끝나는 날까지 계속 올릴 수 있어요" }
    }
}
