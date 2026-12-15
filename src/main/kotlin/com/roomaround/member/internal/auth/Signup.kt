// 인증된 소셜 신원에 가입 단계를 묶고 필수 정보와 선택 취향을 한 번에 저장한다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Consent
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import org.postgresql.util.PSQLException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
internal class Signup(
    private val db: JdbcTemplate,
    private val members: Members,
    private val sessions: Sessions,
    private val settings: AuthSettings,
) {
    @Transactional
    fun begin(
        user: Verified,
        grant: ByteArray?,
    ): LoginResult {
        val identity = user.identity
        val token = Secrets.token()
        val email =
            db.queryForObject(
                """insert into signup(provider,subject,token_hash,verified_email) values (?,?,?,?)
                   on conflict(provider,subject) do update set token_hash=excluded.token_hash,
                   verified_email=coalesce(excluded.verified_email,
                       case when signup.expires_at>clock_timestamp() then signup.verified_email end),
                   pending_email=null,code_hash=null,failures=0,expires_at=excluded.expires_at
                   returning verified_email""",
                String::class.java,
                identity.provider,
                identity.subject,
                Secrets.hash(token),
                user.email,
            )
        val member = members.find(identity)
        val active = member != null && status(member.id) == "ACTIVE"
        if (grant != null) {
            db.update(
                """insert into apple_grant(subject,encrypted_token,expires_at)
                   values (?,?,case when ? then null else clock_timestamp()+interval '15 minutes' end)
                   on conflict(subject) do update set encrypted_token=excluded.encrypted_token,
                   expires_at=excluded.expires_at""",
                identity.subject,
                grant,
                active,
            )
        }
        if (member != null && active) {
            consume(token)
            return LoginResult(NextStep.AUTHENTICATED, session = sessions.issue(member.id.value))
        }
        settings.requirePolicy()
        val progress = SignupProgress(token, email, member?.nickname, settings.termsVersion, settings.privacyVersion)
        return LoginResult(if (email == null) NextStep.VERIFY_EMAIL else NextStep.COMPLETE_SIGNUP, signup = progress)
    }

    @Transactional
    fun complete(request: SignupInput): Tokens {
        settings.requirePolicy()
        val identity = verifiedIdentity(request)
        val member = members.find(identity)
        val id = member?.id ?: MemberId(UUID.randomUUID())
        if (member == null) {
            require(request.nickname.length <= MAX_NICKNAME)
            register(identity, Member(id, request.nickname, null))
        } else if (status(id) != "PENDING" || member.nickname != request.nickname) {
            throw AuthFailure(HttpStatus.CONFLICT.value(), "STATE_CONFLICT")
        }
        consent(id, "terms", settings.termsVersion)
        consent(id, "privacy", settings.privacyVersion)
        request.preferences?.let { savePreferences(id, it) }
        db.update("update member_account set email=?,auth_status='ACTIVE' where id=?", request.email, id.value)
        if (identity.provider == "apple") {
            db.update("update apple_grant set expires_at=null where subject=?", identity.subject)
        }
        consume(request.signupToken)
        return sessions.issue(id.value)
    }

    private fun validateConsent(consent: RequiredConsents) {
        if (!consent.acceptTerms || !consent.acceptPrivacy) {
            throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "CONSENT_REQUIRED")
        }
        if (consent.termsVersion != settings.termsVersion || consent.privacyVersion != settings.privacyVersion) {
            throw AuthFailure(HttpStatus.CONFLICT.value(), "POLICY_CHANGED")
        }
    }

    private fun verifiedIdentity(input: SignupInput): Identity {
        validateConsent(input.consents)
        val (identity, email) =
            db
                .query(
                    """select provider,subject,verified_email from signup
                       where token_hash=? and expires_at>clock_timestamp() for update""",
                    { row, _ ->
                        val identity = Identity(row.getString("provider"), row.getString("subject"))
                        identity to row.getString("verified_email")
                    },
                    Secrets.hash(input.signupToken),
                ).singleOrNull() ?: throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_SIGNUP")
        if (email != input.email) throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "EMAIL_VERIFICATION_REQUIRED")
        return identity
    }

    private fun register(
        identity: Identity,
        member: Member,
    ) {
        try {
            members.register(identity, member)
        } catch (e: DuplicateKeyException) {
            if (e.constraint() == "member_account_nickname_key") {
                throw AuthFailure(HttpStatus.CONFLICT.value(), "NICKNAME_TAKEN")
            }
            throw AuthFailure(HttpStatus.CONFLICT.value(), "STATE_CONFLICT")
        }
    }

    private fun consent(
        member: MemberId,
        policy: String,
        version: String,
    ) {
        val granted =
            db
                .queryForList(
                    """select granted from consent where member_id=? and policy=? and version=?
                       order by id desc limit 1""",
                    Boolean::class.java,
                    member.value,
                    policy,
                    version,
                ).firstOrNull()
        if (granted != true) members.recordConsent(member, Consent(policy, version, granted = true))
    }

    private fun savePreferences(
        id: MemberId,
        input: Taste,
    ) {
        val preference = Preferences(input.genres, input.difficulties, input.fear, input.regions)
        try {
            members.setPreferences(id, preference)
        } catch (e: DataIntegrityViolationException) {
            if (e.constraint() != "preferred_region_region_code_fkey") throw e
            throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_REGION")
        }
    }

    private fun DataIntegrityViolationException.constraint(): String? =
        (mostSpecificCause as? PSQLException)?.serverErrorMessage?.constraint

    private fun status(id: MemberId): String {
        val status =
            db.queryForObject(
                "select auth_status from member_account where id=? for update",
                String::class.java,
                id.value,
            )
        return when (status) {
            "ACTIVE", "PENDING" -> status
            else -> throw AuthFailure(HttpStatus.FORBIDDEN.value(), "FORBIDDEN")
        }
    }

    private companion object {
        const val MAX_NICKNAME = 40
    }

    private fun consume(token: String) {
        db.update("delete from signup where token_hash=?", Secrets.hash(token))
    }
}
