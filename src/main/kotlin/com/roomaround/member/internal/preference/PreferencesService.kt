// 인증된 회원의 취향만 읽고 지역을 포함한 전체 선택을 원자적으로 교체한다.
package com.roomaround.member.internal.preference

import com.roomaround.api.ApiFailure
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import org.postgresql.util.PSQLException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
internal class PreferencesService(
    private val members: Members,
    private val db: JdbcTemplate,
) {
    fun myPreferences(principal: OAuth2AuthenticatedPrincipal): Preferences? = members.preferences(principal.memberId())

    @Transactional
    fun savePreferences(
        principal: OAuth2AuthenticatedPrincipal,
        input: PreferenceInput,
    ): Preferences {
        val member = principal.memberId()
        lockActiveMember(member)
        val preferences = input.validated(members.preferences(member)?.fear)
        try {
            members.setPreferences(member, preferences)
        } catch (e: DataIntegrityViolationException) {
            val constraint = (e.mostSpecificCause as? PSQLException)?.serverErrorMessage?.constraint
            if (constraint != "preferred_region_region_code_fkey") throw e
            throw InvalidPreferenceRegion(e)
        }
        return checkNotNull(members.preferences(member))
    }

    private fun lockActiveMember(member: MemberId) {
        // 이전 공포도 확인과 전체 교체를 같은 회원의 다른 저장 요청과 직렬화한다.
        val active =
            db
                .query(
                    "select id from member_account where id=? and auth_status='ACTIVE' for update",
                    { row, _ -> row.getObject("id", UUID::class.java) },
                    member.value,
                ).singleOrNull()
        if (active == null) throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
    }

    private fun OAuth2AuthenticatedPrincipal.memberId(): MemberId {
        val subject = requireNotNull(getAttribute<String>("sub"))
        return MemberId(UUID.fromString(subject))
    }
}

internal class InvalidPreferenceRegion(
    cause: Throwable,
) : IllegalArgumentException("INVALID_REGION", cause)
