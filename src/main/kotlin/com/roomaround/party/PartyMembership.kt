// 파티 나가기와 해산 명령 및 방장 조치 필요 예외를 정의한다.
package com.roomaround.party

import com.roomaround.member.MemberId

class OwnerActionRequired : IllegalStateException()

interface PartyMembership {
    fun leave(
        partyId: PartyId,
        actor: MemberId,
    )

    fun disband(
        partyId: PartyId,
        actor: MemberId,
    )

    fun leaveAllForWithdrawal(actor: MemberId)
}
