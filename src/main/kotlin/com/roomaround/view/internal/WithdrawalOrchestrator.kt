// 회원 탈퇴 사전 확인과 도메인 간 계정 정리·세션 폐기·외부 연결 해제 후처리를 조율한다.
package com.roomaround.view.internal

import com.roomaround.member.MemberId
import com.roomaround.member.MemberWithdrawal
import com.roomaround.notification.Inbox
import com.roomaround.party.PartyMembership
import com.roomaround.play.PlayRecords
import com.roomaround.view.PartyCard
import com.roomaround.view.PartyScreens
import org.springframework.stereotype.Service
import java.util.UUID

@Service
internal class WithdrawalOrchestrator(
    private val partyScreens: PartyScreens,
    private val partyMembership: PartyMembership,
    private val playRecords: PlayRecords,
    private val inbox: Inbox,
    private val memberWithdrawal: MemberWithdrawal,
) {
    fun plan(actor: MemberId): List<PartyCard> = partyScreens.ownedActiveCards(actor)

    fun withdraw(
        actor: MemberId,
        requestId: UUID,
    ) {
        val outcome =
            memberWithdrawal.withdrawAccount(actor, requestId) {
                partyMembership.leaveAllForWithdrawal(actor)
                playRecords.deleteAllForMember(actor)
                inbox.deleteAllForRecipient(actor)
            }
        if (!outcome.alreadyCompleted && outcome.appleRevocationQueued) {
            memberWithdrawal.dispatchAppleRevocation(actor)
        }
    }
}
