// 방장 위임 요청의 상태와 당사자 권한 검증, 위임 명령 인터페이스를 정의한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.util.UUID

enum class OwnershipTransferStatus {
    PENDING,
    ACCEPTED,
    DECLINED,
    CANCELLED,
}

data class OwnershipTransfer(
    val id: UUID,
    val party: PartyId,
    val fromMember: MemberId,
    val toMember: MemberId,
    val status: OwnershipTransferStatus,
) {
    init {
        require(fromMember != toMember)
    }

    fun visibleTo(actor: MemberId): Boolean = actor == fromMember || actor == toMember

    fun answeredBy(
        actor: MemberId,
        reply: Reply,
    ): OwnershipTransfer {
        if (actor != toMember) throw TransferRecipientRequired()
        if (status != OwnershipTransferStatus.PENDING) throw PartyConflict()
        val next =
            when (reply) {
                Reply.ACCEPTED -> OwnershipTransferStatus.ACCEPTED
                Reply.DECLINED -> OwnershipTransferStatus.DECLINED
            }
        return copy(status = next)
    }

    fun cancelledBy(actor: MemberId): OwnershipTransfer {
        if (actor != fromMember) throw PartyConflict()
        if (status != OwnershipTransferStatus.PENDING) throw PartyConflict()
        return copy(status = OwnershipTransferStatus.CANCELLED)
    }
}

class TransferRecipientRequired : IllegalArgumentException()

interface OwnershipTransfers {
    fun request(
        partyId: PartyId,
        actor: MemberId,
        target: MemberId,
    ): OwnershipTransfer

    fun current(
        partyId: PartyId,
        actor: MemberId,
    ): OwnershipTransfer

    fun answer(
        partyId: PartyId,
        actor: MemberId,
        transferId: UUID,
        reply: Reply,
    ): OwnershipTransfer

    fun cancel(
        partyId: PartyId,
        actor: MemberId,
        transferId: UUID,
    )
}
