// 서버 간 인증 요청 횟수를 공유하고 수명이 끝난 자격 증명을 정리한다.
package com.roomaround.member.internal.auth

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
@EnableScheduling
internal class AuthQuota(
    private val db: JdbcTemplate,
) {
    fun check(
        key: String,
        maximum: Int,
    ) {
        val hits =
            db.queryForObject(
                """insert into auth_quota(bucket,hits,expires_at) values (?,1,now()+interval '1 minute')
                   on conflict(bucket) do update set
                   hits=case when auth_quota.expires_at<=now() then 1 else auth_quota.hits+1 end,
                   expires_at=case when auth_quota.expires_at<=now() then excluded.expires_at else auth_quota.expires_at end
                   returning hits""",
                Int::class.java,
                Secrets.hash(key),
            )
        if (checkNotNull(hits) > maximum) throw AuthFailure(HttpStatus.TOO_MANY_REQUESTS.value(), "RATE_LIMITED")
    }

    @Scheduled(fixedDelayString = "PT15M", initialDelayString = "PT15M")
    fun purge() {
        db.update("delete from auth_quota where expires_at<=now()")
        db.update("delete from login_attempt where expires_at<=now()")
        db.update("delete from signup where expires_at<=now()")
        db.update(
            """delete from apple_grant g where expires_at<=now()
               and not exists (select 1 from signup s where s.provider='apple' and s.subject=g.subject)""",
        )
        db.update("delete from login_session where expires_at<=now()")
    }
}
