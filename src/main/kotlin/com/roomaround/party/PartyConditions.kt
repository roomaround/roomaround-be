// 파티 입력과 필터 제공자가 확인한 범위, 생성 및 수정 결과를 정의한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class PartyCriteria(
    val regions: List<String>,
    val genres: List<String>,
    val difficulties: List<String>,
) {
    internal fun normalized(): PartyCriteria = PartyCriteria(values(regions), values(genres), values(difficulties))

    private fun values(items: List<String>): List<String> {
        require(items.size <= MAX_ITEMS && items.distinct().size == items.size)
        require(items.all { it.isNotBlank() && '\u0000' !in it && it.codePointCount(0, it.length) <= MAX_LENGTH })
        return items.sorted()
    }

    private companion object {
        const val MAX_ITEMS = 50
        const val MAX_LENGTH = 64
    }
}

data class PartyConditions(
    val name: String,
    val intro: String,
    val capacity: Int,
    val expectedAt: Instant,
    val criteria: PartyCriteria,
) {
    internal fun normalized(): PartyConditions {
        require(name.isNotBlank() && '\u0000' !in name && name.codePointCount(0, name.length) <= MAX_NAME)
        require('\u0000' !in intro && intro.codePointCount(0, intro.length) <= MAX_INTRO)
        return copy(criteria = criteria.normalized(), expectedAt = expectedAt.truncatedTo(ChronoUnit.MICROS))
    }

    internal fun validate(
        filters: PartyFilters,
        now: Instant,
        minimum: Int,
        preservedCapacity: Int? = null,
    ) {
        val upperBound = filters.maxCapacity?.coerceAtMost(MAX_CAPACITY)
        val invalidCapacity =
            capacity < minimum ||
                (
                    (preservedCapacity == null || capacity != preservedCapacity) &&
                        (upperBound == null || capacity > upperBound)
                )
        val failure =
            when {
                expectedAt <= now || expectedAt > MAX_EXPECTED_AT -> InvalidSchedule()
                invalidCapacity -> InvalidCapacity()
                !filters.regions.containsAll(criteria.regions) -> InvalidRegion()
                else -> null
            }
        if (failure != null) throw failure
    }

    private companion object {
        const val MAX_NAME = 20
        const val MAX_INTRO = 60
        const val MAX_CAPACITY = 4
        val MAX_EXPECTED_AT: Instant = Instant.parse("9999-12-31T23:59:59.999999Z")
    }
}

data class PartyFilters(
    val maxCapacity: Int?,
    val regions: Set<String>,
)

class InvalidSchedule : IllegalArgumentException()

class InvalidCapacity : IllegalArgumentException()

class InvalidRegion : IllegalArgumentException()

class PartyConflict : IllegalStateException()

class PartyMissing : NoSuchElementException()

class OwnerRequired : IllegalArgumentException()

class CandidateConfirmationRequired(
    val roundId: UUID,
) : IllegalStateException()

interface PartyManagement {
    fun create(
        owner: MemberId,
        requestId: UUID,
        input: PartyConditions,
        filters: PartyFilters,
    ): PartyId

    fun edit(
        id: PartyId,
        actor: MemberId,
        input: PartyConditions,
        filters: PartyFilters,
        confirmedRound: UUID?,
    )
}
