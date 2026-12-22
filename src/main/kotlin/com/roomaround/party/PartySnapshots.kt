// 한 시점에 읽은 파티 정보와 회차별 집계만 화면 모듈에 제공한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.time.Instant

data class VoteProgress(
    val votedCount: Int,
    val eligibleCount: Int,
)

data class PartySnapshot(
    val id: PartyId,
    val name: String,
    val intro: String,
    val criteria: PartyCriteria,
    val capacity: Int,
    val owner: MemberId,
    val members: List<MemberId>,
    val createdAt: Instant,
    val status: PartyStatus,
    val voteProgress: VoteProgress?,
    val needsCompletion: Boolean,
)

interface PartySnapshots {
    fun participating(
        actor: MemberId,
        id: PartyId? = null,
    ): List<PartySnapshot>
}
