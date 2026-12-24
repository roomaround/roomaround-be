// 지명 초대 대상 검색의 분당 호출 한도를 공유 테이블로 제한한다.
package com.roomaround.party.internal

import com.roomaround.api.ApiFailure
import com.roomaround.member.MemberId
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.util.Base64

@Component
internal class InvitationSearchQuota(
    private val db: JdbcTemplate,
    @Value("\${roomaround.invitation.search-limit-per-minute:60}")
    private val searchLimitPerMinute: Int,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun check(actor: MemberId) {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest("invitee-search:${actor.value}".toByteArray(Charsets.UTF_8))
        val bucket = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        val hits =
            db.queryForObject(
                """insert into auth_quota(bucket, hits, expires_at) values (?, 1, clock_timestamp() + interval '1 minute')
                   on conflict(bucket) do update set
                   hits = case when auth_quota.expires_at <= clock_timestamp() then 1 else auth_quota.hits + 1 end,
                   expires_at = case
                       when auth_quota.expires_at <= clock_timestamp() then excluded.expires_at
                       else auth_quota.expires_at
                   end
                   returning hits""",
                Int::class.java,
                bucket,
            )
        if (checkNotNull(hits) > searchLimitPerMinute) {
            throw ApiFailure(HttpStatus.TOO_MANY_REQUESTS.value(), "RATE_LIMITED")
        }
    }
}
