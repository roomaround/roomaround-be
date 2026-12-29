// 회원 탈퇴 트랜잭션에서 개인정보·세션을 정리하고 커밋 후 애플 토큰 해제를 격리 실행한다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Identity
import com.roomaround.member.MemberId
import com.roomaround.member.MemberWithdrawal
import com.roomaround.member.WithdrawalForbidden
import com.roomaround.member.WithdrawalOutcome
import com.roomaround.member.WithdrawalStateConflict
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

@Service
internal class PostgresMemberWithdrawal(
    private val db: JdbcTemplate,
    private val transactions: TransactionTemplate,
    private val settings: AuthSettings,
    private val appleGrant: AppleGrant,
    private val appleRevoker: AppleRevoker,
) : MemberWithdrawal {
    private val log = LoggerFactory.getLogger(PostgresMemberWithdrawal::class.java)

    @Transactional
    override fun withdrawAccount(
        member: MemberId,
        requestId: UUID,
        beforeDeactivate: () -> Unit,
    ): WithdrawalOutcome {
        val status =
            db
                .queryForList(
                    "select auth_status from member_account where id=? for update",
                    String::class.java,
                    member.value,
                ).singleOrNull() ?: throw WithdrawalForbidden()
        if (status == STATUS_WITHDRAWN) {
            return handleAlreadyWithdrawn(member, requestId)
        }
        if (status != STATUS_ACTIVE) {
            throw WithdrawalForbidden()
        }

        beforeDeactivate()

        val appleGrantRow = detachIdentitiesAndCaptureAppleGrant(member)
        purgePersonalData(member)
        anonymizeAndRevokeSessions(member)
        db.update(
            "insert into member_withdrawal(member_id,request_id) values (?,?)",
            member.value,
            requestId,
        )
        if (appleGrantRow != null) {
            db.update(
                """insert into apple_revocation(member_id,subject,encrypted_token,status)
                   values (?,?,?,'PENDING')""",
                member.value,
                appleGrantRow.subject,
                appleGrantRow.encryptedToken,
            )
        }
        return WithdrawalOutcome(
            alreadyCompleted = false,
            appleRevocationQueued = appleGrantRow != null,
        )
    }

    override fun dispatchAppleRevocation(member: MemberId) {
        val claimed = claimRevocation(member) ?: return
        executeRevocation(claimed)
    }

    override fun retryPendingAppleRevocations(limit: Int): Int {
        require(limit > 0)
        val candidates =
            db.queryForList(
                """select member_id
                   from apple_revocation
                   where status in ('PENDING', 'FAILED')
                   order by updated_at asc, member_id asc
                   limit ?""",
                UUID::class.java,
                limit,
            )
        var processed = 0
        for (memberId in candidates) {
            val claimed = claimRevocation(MemberId(checkNotNull(memberId))) ?: continue
            executeRevocation(claimed)
            processed++
        }
        return processed
    }

    private fun handleAlreadyWithdrawn(
        member: MemberId,
        requestId: UUID,
    ): WithdrawalOutcome {
        val recorded =
            db
                .queryForList(
                    "select request_id from member_withdrawal where member_id=?",
                    UUID::class.java,
                    member.value,
                ).singleOrNull()
        if (recorded == requestId) {
            return WithdrawalOutcome(alreadyCompleted = true, appleRevocationQueued = false)
        }
        throw WithdrawalStateConflict()
    }

    private fun detachIdentitiesAndCaptureAppleGrant(member: MemberId): AppleRevocationPayload? {
        val identities =
            db.query(
                "select provider,subject from social_identity where member_id=?",
                { row, _ -> Identity(row.getString("provider"), row.getString("subject")) },
                member.value,
            )
        var applePayload: AppleRevocationPayload? = null
        identities.forEach { identity ->
            db.update("delete from signup where provider=? and subject=?", identity.provider, identity.subject)
            if (identity.provider == PROVIDER_APPLE) {
                val token =
                    db
                        .query(
                            "select encrypted_token from apple_grant where subject=? for update",
                            { row, _ -> row.getBytes("encrypted_token") },
                            identity.subject,
                        ).singleOrNull()
                db.update("delete from apple_grant where subject=?", identity.subject)
                if (token != null) {
                    applePayload = AppleRevocationPayload(member, identity.subject, token)
                }
            }
        }
        db.update("delete from social_identity where member_id=?", member.value)
        return applePayload
    }

    private fun purgePersonalData(member: MemberId) {
        db.update("delete from preferred_region where member_id=?", member.value)
        db.update("delete from preference where member_id=?", member.value)
        db.update("delete from bookmark where member_id=?", member.value)
        db.update(
            "delete from member_block where blocker_id=? or blocked_id=?",
            member.value,
            member.value,
        )
    }

    private fun anonymizeAndRevokeSessions(member: MemberId) {
        val anonymizedNickname = "$WITHDRAWN_NICKNAME_PREFIX${member.value}"
        db.update(
            """update member_account
               set auth_status='WITHDRAWN', email=null, avatar=null, nickname=?
               where id=?""",
            anonymizedNickname,
            member.value,
        )
        db.update("update login_session set revoked=true where member_id=? and not revoked", member.value)
        db.update(
            "delete from refresh_token where session_id in (select id from login_session where member_id=?)",
            member.value,
        )
    }

    private fun claimRevocation(member: MemberId): AppleRevocationPayload? =
        transactions.execute {
            db
                .query(
                    """update apple_revocation
                       set status='REVOKING', attempts=attempts+1, updated_at=clock_timestamp()
                       where member_id=? and status in ('PENDING', 'FAILED')
                       returning subject, encrypted_token""",
                    { row, _ ->
                        val encrypted = checkNotNull(row.getBytes("encrypted_token"))
                        AppleRevocationPayload(member, row.getString("subject"), encrypted)
                    },
                    member.value,
                ).singleOrNull()
        }

    @Suppress("TooGenericExceptionCaught")
    private fun executeRevocation(payload: AppleRevocationPayload) {
        // 외부 애플 연결 해제 실패는 커밋된 탈퇴에 영향을 주지 않고 FAILED 상태로 격리한다.
        try {
            val clientId = settings.audience(StartLogin(Provider.APPLE, Platform.IOS))
            val refreshToken = appleGrant.decrypt(payload.subject, payload.encryptedToken)
            appleRevoker.revoke(clientId, refreshToken)
            recordRevocationOutcome(payload.member, errorCode = null)
        } catch (failure: Exception) {
            val errorCode =
                when (failure) {
                    is AuthFailure -> failure.code
                    is IllegalArgumentException -> "INVALID_GRANT_DATA"
                    else -> "APPLE_REVOKE_FAILED"
                }
            log.warn(
                "Apple token revocation failed for memberId={} errorCode={}",
                payload.member.value,
                errorCode,
            )
            recordRevocationOutcome(payload.member, errorCode = errorCode)
        }
    }

    private fun recordRevocationOutcome(
        member: MemberId,
        errorCode: String?,
    ) {
        transactions.executeWithoutResult {
            if (errorCode == null) {
                db.update(
                    """update apple_revocation
                       set status='REVOKED', encrypted_token=null, last_error_code=null,
                           revoked_at=clock_timestamp(), updated_at=clock_timestamp()
                       where member_id=?""",
                    member.value,
                )
            } else {
                db.update(
                    """update apple_revocation
                       set status='FAILED', last_error_code=?, updated_at=clock_timestamp()
                       where member_id=?""",
                    errorCode,
                    member.value,
                )
            }
        }
    }

    private data class AppleRevocationPayload(
        val member: MemberId,
        val subject: String,
        val encryptedToken: ByteArray,
    )

    private companion object {
        const val STATUS_ACTIVE = "ACTIVE"
        const val STATUS_WITHDRAWN = "WITHDRAWN"
        const val PROVIDER_APPLE = "apple"
        const val WITHDRAWN_NICKNAME_PREFIX = "withdrawn:"
    }
}
