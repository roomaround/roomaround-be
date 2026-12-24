// 플레이 성과의 시간 계산, 실패 시 시간 누락과 음수·불일치 입력 거부를 검증한다.
package com.roomaround.play

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PerformanceTest {
    @Test
    fun `성공 기록은 총시간에서 누락된 경과 또는 남은 시간을 계산한다`() {
        val fromElapsed = Performance(elapsedSeconds = 3400, remainingSeconds = null, hints = 1, escaped = true)
        assertEquals(Performance(3400, 200, 1, true), fromElapsed.resolve(3600))

        val fromRemaining = Performance(elapsedSeconds = null, remainingSeconds = 200, hints = 0, escaped = true)
        assertEquals(Performance(3400, 200, 0, true), fromRemaining.resolve(3600))

        val bothKnown = Performance(elapsedSeconds = 3400, remainingSeconds = 200, hints = 2, escaped = true)
        assertEquals(bothKnown, bothKnown.resolve(3600))

        val unknownDuration = Performance(elapsedSeconds = 2500, remainingSeconds = 500, hints = 0, escaped = true)
        assertEquals(unknownDuration, unknownDuration.resolve(null))
    }

    @Test
    fun `실패 기록은 두 시간 필드를 비워야 한다`() {
        val failure = Performance(elapsedSeconds = null, remainingSeconds = null, hints = 2, escaped = false)
        val resolved = failure.resolve(3600)
        assertEquals(false, resolved.escaped)
        assertEquals(2, resolved.hints)
        assertNull(resolved.elapsedSeconds)
        assertNull(resolved.remainingSeconds)

        assertThrows<InvalidPerformance> { Performance(100, null, 1, escaped = false) }
        assertThrows<InvalidPerformance> { Performance(null, 100, 1, escaped = false) }
        assertThrows<InvalidPerformance> { Performance(100, 200, 1, escaped = false) }
    }

    @Test
    fun `음수 힌트, 시간 불일치, 총시간 미상 한쪽 누락과 구버전 null 성공 여부는 거절한다`() {
        assertThrows<InvalidPerformance> { Performance(100, 200, -1, escaped = true) }
        assertThrows<InvalidPerformance> { Performance(-1, 200, 0, escaped = true) }
        assertThrows<InvalidPerformance> { Performance(100, -1, 0, escaped = true) }
        assertThrows<InvalidPerformance> { Performance(null, null, 0, escaped = true) }

        val mismatch = Performance(3000, 500, 0, escaped = true)
        assertThrows<InvalidPerformance> { mismatch.resolve(3600) }

        val exceedsDuration = Performance(4000, null, 0, escaped = true)
        assertThrows<InvalidPerformance> { exceedsDuration.resolve(3600) }

        val onlyElapsed = Performance(3000, null, 0, escaped = true)
        assertThrows<InvalidPerformance> { onlyElapsed.resolve(null) }

        val legacy = Performance(3400, 200, 1, escaped = null)
        assertThrows<InvalidPerformance> { legacy.resolve(3600) }
    }
}
