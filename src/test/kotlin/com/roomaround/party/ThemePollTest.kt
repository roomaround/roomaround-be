// 실제 시간을 기다리지 않고 마감 순간과 최다 득표 판정을 검증한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class ThemePollTest {
    private val owner = MemberId(UUID.randomUUID())
    private val guest = MemberId(UUID.randomUUID())
    private val electors = setOf(owner, guest)
    private val themes = List(3) { ThemeId(UUID.randomUUID()) }
    private val round = Recommendation(UUID.randomUUID(), themes)
    private val start = Instant.parse("2026-12-13T00:00:00Z")
    private val end = start.plus(5, ChronoUnit.DAYS)

    @Test
    fun `마감 직전까지 허용하고 정확히 마감 시각이면 미제출자가 있어도 집계한다`() {
        val poll = ThemePoll(round, electors, start, mapOf(owner to themes.first()))
        assertEquals(PollResult.Voting, poll.resultAt(end.minusNanos(1)))
        assertEquals(PollResult.Selected(themes.first()), poll.resultAt(end))
        assertThrows<IllegalStateException> { poll.submit(guest, round.roundId, themes.last(), end) }
    }

    @Test
    fun `예정 시각과 5일 중 먼저 오는 시각부터 표를 받지 않는다`() {
        val early = start.plusSeconds(30)
        val first = ThemePoll(round, electors, start, emptyMap(), expectedAt = early)
        assertEquals(PollResult.Voting, first.resultAt(early.minusNanos(1)))
        assertEquals(PollResult.Invalid, first.resultAt(early))
        val later = ThemePoll(round, electors, start, emptyMap(), expectedAt = end.plusSeconds(1))
        assertEquals(PollResult.Invalid, later.resultAt(end))
    }

    @Test
    fun `무투표는 무효이고 동률은 공동 최다 후보만 확정할 수 있다`() {
        assertEquals(PollResult.Invalid, ThemePoll(round, electors, start, emptyMap()).resultAt(end))
        val tied = ThemePoll(round, electors, start, mapOf(owner to themes.first(), guest to themes.last()))
        assertThrows<IllegalArgumentException> { tied.breakTie(themes[1], end) }
        assertEquals(PollResult.Selected(themes.last()), tied.breakTie(themes.last(), end))
    }

    @Test
    fun `중복 후보와 잘못된 회차 및 비참여자 투표를 거절한다`() {
        assertThrows<IllegalArgumentException> { Recommendation(UUID.randomUUID(), List(3) { themes.first() }) }
        val poll = ThemePoll(round, electors, start, emptyMap())
        assertThrows<IllegalArgumentException> { poll.submit(owner, UUID.randomUUID(), themes.first(), start) }
        assertThrows<IllegalArgumentException> {
            poll.submit(MemberId(UUID.randomUUID()), round.roundId, themes.first(), start)
        }
    }
}
