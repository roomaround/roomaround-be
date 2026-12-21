// 인증된 회원의 취향만 읽고 지역을 포함한 전체 선택을 원자적으로 교체한다.
package com.roomaround.member.internal.preference

import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import org.postgresql.util.PSQLException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
internal class PreferencesService(
    private val members: Members,
) {
    fun myPreferences(principal: OAuth2AuthenticatedPrincipal): Preferences? = members.preferences(principal.memberId())

    @Transactional
    fun savePreferences(
        principal: OAuth2AuthenticatedPrincipal,
        input: PreferenceInput,
    ): Preferences {
        val member = principal.memberId()
        val preferences = input.validated()
        try {
            members.setPreferences(member, preferences)
        } catch (e: DataIntegrityViolationException) {
            val constraint = (e.mostSpecificCause as? PSQLException)?.serverErrorMessage?.constraint
            if (constraint != "preferred_region_region_code_fkey") throw e
            throw IllegalArgumentException("INVALID_REGION", e)
        }
        return checkNotNull(members.preferences(member))
    }

    private fun OAuth2AuthenticatedPrincipal.memberId(): MemberId {
        val subject = requireNotNull(getAttribute<String>("sub"))
        return MemberId(UUID.fromString(subject))
    }
}
