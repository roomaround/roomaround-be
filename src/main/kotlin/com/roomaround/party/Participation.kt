// 지명 초대의 수신자와 기존 응답을 확인하고 같은 수락을 한 번만 반영한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.util.UUID

@JvmInline
value class PartyId(
    val value: UUID,
)

enum class Reply { ACCEPTED, DECLINED }

data class Invitation(
    val id: UUID,
    val party: PartyId,
    val sender: MemberId,
    val recipient: MemberId,
    val reply: Reply? = null,
) {
    fun answeredBy(
        actor: MemberId,
        requested: Reply,
    ): Invitation {
        require(actor == recipient)
        check(reply == null || reply == requested)
        return copy(reply = requested)
    }
}
