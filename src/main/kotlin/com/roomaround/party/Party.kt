// 파티의 권한과 정원, 투표를 시작할 수 있는 조건을 검증한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.time.Instant

internal class Party(
    val id: PartyId,
    val owner: MemberId,
    private val capacity: Int,
    val members: Set<MemberId>,
    val expectedAt: Instant?,
    val disbandedAt: Instant? = null,
) {
    init {
        require(owner in members && members.size <= capacity)
    }

    val full: Boolean get() = members.size == capacity

    val disbanded: Boolean get() = disbandedAt != null

    val vacancies: Int get() = (capacity - members.size).coerceAtLeast(0)

    fun requireActive() {
        if (disbanded) throw PartyConflict()
    }

    fun expired(now: Instant): Boolean = expectedAt != null && expectedAt <= now

    fun requireUpcoming(now: Instant) = check(!expired(now))

    fun requireOwner(actor: MemberId) = require(actor == owner)

    fun requireMember(actor: MemberId) = require(actor in members)

    fun requireVacancy(recipient: MemberId) = check(!full && recipient !in members)
}
