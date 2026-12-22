// 합성 예약 안내문으로 날짜·시각 변환, 누락·모호함 판정과 입력 검증, 수기 보완 흐름을 검증한다.
package com.roomaround.party

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class BookingDraftParserTest {
    @Test
    fun `표준 안내문에서 지점과 한국 시각 UTC 변환 및 인원을 모두 추출한다`() {
        val draft = BookingDraftParser.parse("열쇠방 홍대점 2027년 1월 20일 18시 2명")
        assertEquals("열쇠방 홍대점", draft.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), draft.scheduledAt)
        assertEquals(2, draft.headcount)
        assertEquals(emptyList<BookingDraftField>(), draft.missing)
    }

    @Test
    fun `라벨 형식 안내문과 다양한 날짜·시각 표기를 UTC로 변환한다`() {
        val labeled =
            BookingDraftParser.parse(
                """
                [예약 안내]
                지점: 열쇠방 강남 2호점
                일시: 2027-03-15 14:30
                인원: 4명
                """.trimIndent(),
            )
        assertEquals("열쇠방 강남 2호점", labeled.venueName)
        assertEquals(Instant.parse("2027-03-15T05:30:00Z"), labeled.scheduledAt)
        assertEquals(4, labeled.headcount)
        assertTrue(labeled.missing.isEmpty())

        val rollover = BookingDraftParser.parse("매장: 별빛방탈출 건대점\n날짜: 2027.01.20\n시간: 오전 2시 15분\n인원: 3")
        assertEquals("별빛방탈출 건대점", rollover.venueName)
        assertEquals(Instant.parse("2027-01-19T17:15:00Z"), rollover.scheduledAt)
        assertEquals(3, rollover.headcount)
        assertTrue(rollover.missing.isEmpty())

        val meridiemColon = BookingDraftParser.parse("코드룸 신촌점 2027/05/01 PM 6:05 2인")
        assertEquals("코드룸 신촌점", meridiemColon.venueName)
        assertEquals(Instant.parse("2027-05-01T09:05:00Z"), meridiemColon.scheduledAt)
        assertEquals(2, meridiemColon.headcount)
        assertTrue(meridiemColon.missing.isEmpty())

        val zeroPadded = BookingDraftParser.parse("미로방 혜화점 2027-06-10 09시 2명")
        assertEquals(Instant.parse("2027-06-10T00:00:00Z"), zeroPadded.scheduledAt)
        assertTrue(zeroPadded.missing.isEmpty())
    }

    @Test
    fun `누락된 필드는 임의로 채우지 않고 missing 목록에 순서대로 표시한다`() {
        val noHeadcount = BookingDraftParser.parse("열쇠방 홍대점 2027년 1월 20일 18시")
        assertEquals("열쇠방 홍대점", noHeadcount.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), noHeadcount.scheduledAt)
        assertNull(noHeadcount.headcount)
        assertEquals(listOf(BookingDraftField.HEADCOUNT), noHeadcount.missing)

        val none = BookingDraftParser.parse("예약 안내드립니다. 방문 전 확인 부탁드립니다.")
        assertNull(none.venueName)
        assertNull(none.scheduledAt)
        assertNull(none.headcount)
        assertEquals(
            listOf(BookingDraftField.VENUE, BookingDraftField.SCHEDULE, BookingDraftField.HEADCOUNT),
            none.missing,
        )

        // 수기 보완 시 누락 필드만 채워 최종 예약 입력 값을 구성할 수 있다.
        val supplemented =
            noHeadcount.copy(
                headcount = noHeadcount.headcount ?: 3,
                missing = emptyList(),
            )
        assertEquals("열쇠방 홍대점", supplemented.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), supplemented.scheduledAt)
        assertEquals(3, supplemented.headcount)
        assertTrue(supplemented.missing.isEmpty())
    }

    @Test
    fun `모호하거나 잘못된 지점·날짜·시각·인원은 missing으로 표시한다`() {
        val ambiguousVenue = BookingDraftParser.parse("열쇠방 홍대점 또는 열쇠방 강남점 2027-01-20 18:00 2명")
        assertNull(ambiguousVenue.venueName)
        assertEquals(listOf(BookingDraftField.VENUE), ambiguousVenue.missing)

        val bareHour = BookingDraftParser.parse("열쇠방 홍대점 2027년 1월 20일 6시 2명")
        assertNull(bareHour.scheduledAt)
        assertEquals(listOf(BookingDraftField.SCHEDULE), bareHour.missing)

        val missingYear = BookingDraftParser.parse("열쇠방 홍대점 1월 20일 18시 2명")
        assertNull(missingYear.scheduledAt)
        assertEquals(listOf(BookingDraftField.SCHEDULE), missingYear.missing)

        val invalidDate = BookingDraftParser.parse("열쇠방 홍대점 2027년 2월 30일 18시 2명")
        assertNull(invalidDate.scheduledAt)
        assertEquals(listOf(BookingDraftField.SCHEDULE), invalidDate.missing)

        val invalidTime = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 25:00 2명")
        assertNull(invalidTime.scheduledAt)
        assertEquals(listOf(BookingDraftField.SCHEDULE), invalidTime.missing)

        val multipleDates = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 변경 2027-01-21 18:00 2명")
        assertNull(multipleDates.scheduledAt)
        assertEquals(listOf(BookingDraftField.SCHEDULE), multipleDates.missing)

        val multipleTimes = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 18:00 또는 19:00 2명")
        assertNull(multipleTimes.scheduledAt)
        assertEquals(listOf(BookingDraftField.SCHEDULE), multipleTimes.missing)

        val multipleHeadcounts = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 18:00 2명 또는 3명")
        assertNull(multipleHeadcounts.headcount)
        assertEquals(listOf(BookingDraftField.HEADCOUNT), multipleHeadcounts.missing)

        val zeroHeadcount = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 18:00 0명")
        assertNull(zeroHeadcount.headcount)
        assertEquals(listOf(BookingDraftField.HEADCOUNT), zeroHeadcount.missing)

        val overflowHeadcount = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 18:00 999999999999999999명")
        assertNull(overflowHeadcount.headcount)
        assertEquals(listOf(BookingDraftField.HEADCOUNT), overflowHeadcount.missing)
    }

    @Test
    fun `단가 표기와 일반 명사 접미사는 인원이나 지점으로 오인하지 않는다`() {
        val draft = BookingDraftParser.parse("1인당 25000원, 평점 10점 만점, 유의점 확인, 열쇠방 홍대점 2027-01-20 18:00 2명")
        assertEquals("열쇠방 홍대점", draft.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), draft.scheduledAt)
        assertEquals(2, draft.headcount)
        assertTrue(draft.missing.isEmpty())
    }

    @Test
    fun `빈 라벨이나 줄바꿈 뒤의 다음 줄 토큰을 지점·인원으로 오추출하지 않는다`() {
        val emptyHeadcount = BookingDraftParser.parse("지점: 열쇠방 홍대점\n인원:\n2027-01-20 18:00")
        assertEquals("열쇠방 홍대점", emptyHeadcount.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), emptyHeadcount.scheduledAt)
        assertNull(emptyHeadcount.headcount)
        assertEquals(listOf(BookingDraftField.HEADCOUNT), emptyHeadcount.missing)

        val emptyVenue = BookingDraftParser.parse("지점:\n일시: 2027-01-20 18:00\n인원: 2명")
        assertNull(emptyVenue.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), emptyVenue.scheduledAt)
        assertEquals(2, emptyVenue.headcount)
        assertEquals(listOf(BookingDraftField.VENUE), emptyVenue.missing)

        val prevLineToken = BookingDraftParser.parse("2027년\n열쇠방 홍대점 2027-01-20 18:00 2명")
        assertEquals("열쇠방 홍대점", prevLineToken.venueName)
        assertEquals(Instant.parse("2027-01-20T09:00:00Z"), prevLineToken.scheduledAt)
        assertEquals(2, prevLineToken.headcount)
        assertTrue(prevLineToken.missing.isEmpty())

        val splitInlineHeadcount = BookingDraftParser.parse("열쇠방 홍대점 2027-01-20 18:00 2\n명단 확인")
        assertNull(splitInlineHeadcount.headcount)
        assertEquals(listOf(BookingDraftField.HEADCOUNT), splitInlineHeadcount.missing)
    }

    @Test
    fun `공백·널 문자·길이 초과 입력을 거부하고 원문을 예외 메시지에 남기지 않는다`() {
        val secret = "SYNTHETIC-SECRET-MARKER"
        assertThrows(IllegalArgumentException::class.java) { BookingDraftParser.parse("") }
        assertThrows(IllegalArgumentException::class.java) { BookingDraftParser.parse("   \n\t  ") }
        val nullFailure =
            assertThrows(IllegalArgumentException::class.java) {
                BookingDraftParser.parse("$secret\u0000")
            }
        assertEquals("INVALID_BOOKING_TEXT", nullFailure.message)
        val tooLongFailure =
            assertThrows(IllegalArgumentException::class.java) {
                BookingDraftParser.parse(secret + "가".repeat(3000))
            }
        assertEquals("INVALID_BOOKING_TEXT", tooLongFailure.message)
    }
}
