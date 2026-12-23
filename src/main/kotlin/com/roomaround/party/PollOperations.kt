// 비밀 투표 시작과 표 제출, 일정 재설정의 공개 계약과 도메인 오류를 정의한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import java.time.Instant
import java.util.UUID

class AlreadyVoted : IllegalStateException()

class PollClosed : IllegalStateException()

class ElectorRequired : IllegalArgumentException()

interface PollOperations {
    fun start(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ): RoundDetail

    fun vote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): RoundDetail

    fun reschedule(
        id: PartyId,
        actor: MemberId,
        roundId: UUID?,
        expectedAt: Instant,
    )
}
