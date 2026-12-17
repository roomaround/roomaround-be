// 가입 토큰이 유효할 때만 닉네임을 조회하며 입력한 이름을 예약하지 않는다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Nickname
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service

@Service
internal class NicknameLookup(
    private val db: JdbcTemplate,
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

    private companion object {
        const val CHECK_LIMIT = 60
    }
}
