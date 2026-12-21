// 가입과 프로필 편집에서 같은 조회 한도를 사용하며 이름을 예약하지 않는다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Nickname
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.util.UUID

@Service
internal class NicknameLookup(
    private val db: JdbcTemplate,
    private val profiles: Profiles,
    private val quota: AuthQuota,
) {
    fun availability(
        input: NicknameCheck,
        source: String,
    ): Availability {
        quota.check("nickname:$source", CHECK_LIMIT)
        Nickname.validate(input.nickname)
        val rows =
            db.queryForList(
                """select not exists(select 1 from member_account
                   where lower(nickname collate "C")=lower(cast(? as text) collate "C"))
                   from signup where token_hash=? and expires_at>clock_timestamp()""",
                Boolean::class.java,
                input.nickname,
                Secrets.hash(input.signupToken),
            )
        val available = rows.singleOrNull() ?: throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_SIGNUP")
        return Availability(available)
    }

    fun availability(
        id: UUID,
        nickname: String,
        source: String,
    ): Availability {
        quota.check("nickname:$source", CHECK_LIMIT)
        val current = profiles.find(id) ?: throw AuthFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
        if (current.nickname == nickname) return Availability(true)
        Nickname.validate(nickname)
        val available =
            db.queryForObject(
                """select not exists(select 1 from member_account
                   where lower(nickname collate "C")=lower(cast(? as text) collate "C") and id<>?)""",
                Boolean::class.java,
                nickname,
                id,
            )
        return Availability(checkNotNull(available))
    }

    private companion object {
        const val CHECK_LIMIT = 60
    }
}
