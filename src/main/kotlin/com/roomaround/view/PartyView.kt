// 홈과 내 파티에서 동일한 진행 상태에 회원별 할 일을 조합한다.
package com.roomaround.view

import com.roomaround.community.Community
import com.roomaround.member.MemberId
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.PartyStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

data class PartyView(
    val status: PartyStatus,
    val needsReview: Boolean,
)

@Service
class PartyViews(
    private val parties: Parties,
    private val community: Community,
) {
    @Transactional
    fun forMember(
        id: PartyId,
        actor: MemberId,
    ): PartyView {
        val status = parties.status(id, actor)
        return PartyView(status, status.canReview && !community.reviewed(actor, id))
    }
}
