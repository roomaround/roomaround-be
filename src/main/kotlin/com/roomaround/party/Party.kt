// 파티의 권한과 정원, 투표를 시작할 수 있는 조건을 검증한다.
package com.roomaround.party

import com.roomaround.member.MemberId

internal class Party(
    val id: PartyId,
    val owner: MemberId,
    private val capacity: Int,
    val members: Set<MemberId>,
) {
    init {
        require(owner in members && members.size <= capacity)
    }

    val full: Boolean get() = members.size == capacity

    fun requireOwner(actor: MemberId) = require(actor == owner)

    fun requireMember(actor: MemberId) = require(actor in members)

    fun requireVacancy(recipient: MemberId) = check(!full && recipient !in members)
}
