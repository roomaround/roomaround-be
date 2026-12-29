// 회원 탈퇴 시 계정 정리, 세션 폐기와 애플 외부 연결 해제 후처리 경계를 정의한다.
package com.roomaround.member

import java.util.UUID

class WithdrawalStateConflict : IllegalStateException()

class WithdrawalForbidden : IllegalStateException()

data class WithdrawalOutcome(
    val alreadyCompleted: Boolean,
    val appleRevocationQueued: Boolean,
)

interface MemberWithdrawal {
    fun withdrawAccount(
        member: MemberId,
        requestId: UUID,
        beforeDeactivate: () -> Unit,
    ): WithdrawalOutcome

    fun dispatchAppleRevocation(member: MemberId)

    fun retryPendingAppleRevocations(limit: Int = DEFAULT_RETRY_LIMIT): Int

    companion object {
        const val DEFAULT_RETRY_LIMIT = 50
    }
}
