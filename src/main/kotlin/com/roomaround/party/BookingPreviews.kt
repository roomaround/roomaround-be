// 예약 안내문에서 지점과 한국 시각, 인원 초안을 추출하고 누락 또는 모호한 항목을 표시한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

enum class BookingDraftField {
    VENUE,
    SCHEDULE,
    HEADCOUNT,
}

data class BookingDraft(
    val venueName: String?,
    val scheduledAt: Instant?,
    val headcount: Int?,
    val missing: List<BookingDraftField>,
) {
    init {
        require(headcount == null || headcount > 0)
    }
}

interface BookingPreviews {
    fun preview(
        id: PartyId,
        actor: MemberId,
        text: String,
    ): BookingDraft
}

object BookingDraftParser {
    private const val DAY_GROUP = 3
    private const val MINUTE_GROUP = 3
    private const val MAX_TEXT_LENGTH = 3000
    private const val MAX_VENUE_LENGTH = 100
    private const val NOON = 12
    private const val MIN_YEAR = 2000
    private const val MAX_YEAR = 9999
    private const val MAX_HOUR = 23
    private const val MAX_MINUTE = 59
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")

    private val WHITESPACE = Regex("""\s+""")
    private val LABELED_VENUE = Regex("""(?:지점|매장|장소)[ \t]*[:：][ \t]*([^\r\n,|/]+)""")
    private val BRANCH_TOKEN =
        Regex(
            """((?:[가-힣A-Za-z0-9][가-힣A-Za-z0-9&'\-]*[ \t]+){0,2}[가-힣A-Za-z0-9][가-힣A-Za-z0-9&'\-]*점)""" +
                """(?=\s|$|[,/|)·])""",
        )
    private val PURE_SCORE = Regex("""^\d+점$""")

    private val GENERIC_VENUE_WORDS =
        setOf(
            "점",
            "지점",
            "매장",
            "매점",
            "장점",
            "단점",
            "만점",
            "관점",
            "시점",
            "평점",
            "별점",
            "유의점",
            "주의점",
            "참고점",
            "총점",
            "감점",
            "가점",
            "득점",
            "실점",
        )
    private val LEADING_NOISE_WORDS =
        setOf(
            "예약",
            "예약처",
            "안내",
            "방문",
            "위치",
            "장소",
            "매장",
            "지점",
            "문의",
            "주소",
            "모임",
            "파티",
            "일시",
            "날짜",
        )

    private val KOREAN_DATE = Regex("""(?<!\d)(\d{4})[ \t]*년[ \t]*(\d{1,2})[ \t]*월[ \t]*(\d{1,2})[ \t]*일""")
    private val NUMERIC_DATE = Regex("""(?<!\d)(\d{4})[-./](\d{1,2})[-./](\d{1,2})(?!\d)""")

    private val MERIDIEM_KOREAN_TIME =
        Regex("""(오전|오후|AM|PM)[ \t]*(\d{1,2})[ \t]*시(?!간)(?:[ \t]*(\d{1,2})[ \t]*분)?""", RegexOption.IGNORE_CASE)
    private val MERIDIEM_COLON_TIME =
        Regex("""(오전|오후|AM|PM)[ \t]*(\d{1,2}):(\d{2})(?!\d)""", RegexOption.IGNORE_CASE)
    private val COLON_24H_TIME = Regex("""(?<!\d)(\d{2}):(\d{2})(?!\d)""")
    private val BARE_KOREAN_TIME = Regex("""(?<!\d)(\d{1,2})[ \t]*시(?!간)(?:[ \t]*(\d{1,2})[ \t]*분)?""")

    private val LABELED_HEADCOUNT =
        Regex("""(?:인원|참여[ \t]*인원|예약[ \t]*인원)[ \t]*[:：][ \t]*(\d+)(?:[ \t]*(?:명|인))?(?!\d|당)""")
    private val INLINE_HEADCOUNT = Regex("""(?<![\d.])(\d+)[ \t]*(?:명|인)(?!당|[가-힣A-Za-z0-9])""")

    fun normalizeText(raw: String): String {
        val codePoints = raw.codePointCount(0, raw.length)
        require(raw.isNotBlank() && '\u0000' !in raw && codePoints in 1..MAX_TEXT_LENGTH) {
            "INVALID_BOOKING_TEXT"
        }
        return raw
    }

    fun parse(raw: String): BookingDraft {
        val text = normalizeText(raw)
        val venueName = extractVenue(text)
        val date = extractDate(text)
        val time = extractTime(text)
        val scheduledAt =
            if (date == null || time == null) null else LocalDateTime.of(date, time).atZone(KST).toInstant()
        val headcount = extractHeadcount(text)
        val missing =
            buildList {
                if (venueName == null) add(BookingDraftField.VENUE)
                if (scheduledAt == null) add(BookingDraftField.SCHEDULE)
                if (headcount == null) add(BookingDraftField.HEADCOUNT)
            }
        return BookingDraft(venueName, scheduledAt, headcount, missing)
    }

    private fun extractVenue(text: String): String? {
        val labeled =
            LABELED_VENUE
                .findAll(text)
                .map {
                    it.groupValues[1]
                        .replace(WHITESPACE, " ")
                        .trim()
                        .trimEnd('.', ',', ';', ':')
                        .trim()
                }.filter { it.isNotEmpty() && it.length <= MAX_VENUE_LENGTH }
                .toSet()
        if (labeled.isNotEmpty()) {
            return labeled.singleOrNull()
        }
        val candidates =
            BRANCH_TOKEN
                .findAll(text)
                .map { cleanBranchCandidate(it.groupValues[1]) }
                .filterNotNull()
                .toSet()
        return candidates.singleOrNull()
    }

    private fun cleanBranchCandidate(raw: String): String? {
        val tokens =
            raw
                .replace(WHITESPACE, " ")
                .trim()
                .split(' ')
                .toMutableList()
        while (tokens.size > 1 && tokens.first() in LEADING_NOISE_WORDS) {
            tokens.removeAt(0)
        }
        val cleaned = tokens.joinToString(" ").trim()
        val last = tokens.lastOrNull() ?: return null
        return when {
            cleaned.isEmpty() || cleaned.length > MAX_VENUE_LENGTH -> null
            cleaned in GENERIC_VENUE_WORDS || last in GENERIC_VENUE_WORDS -> null
            PURE_SCORE.matches(cleaned) -> null
            else -> cleaned
        }
    }

    private fun extractDate(text: String): LocalDate? {
        val found = mutableSetOf<LocalDate>()
        val matches = KOREAN_DATE.findAll(text) + NUMERIC_DATE.findAll(text)
        var invalid = false
        for (match in matches) {
            val date = parseLocalDate(match.groupValues[1], match.groupValues[2], match.groupValues[DAY_GROUP])
            if (date == null) invalid = true else found.add(date)
        }
        return if (invalid) null else found.singleOrNull()
    }

    private fun parseLocalDate(
        yearText: String,
        monthText: String,
        dayText: String,
    ): LocalDate? {
        val year = yearText.toIntOrNull()
        val month = monthText.toIntOrNull()
        val day = dayText.toIntOrNull()
        val inRange = year != null && month != null && day != null
        return if (!inRange || year !in MIN_YEAR..MAX_YEAR) {
            null
        } else {
            try {
                LocalDate.of(year, month, day)
            } catch (_: DateTimeException) {
                null
            }
        }
    }

    private fun extractTime(text: String): LocalTime? {
        val claimed = mutableListOf<IntRange>()
        val found = mutableSetOf<LocalTime>()
        var invalid = false

        fun record(
            range: IntRange,
            time: LocalTime?,
        ) {
            claimed.add(range)
            if (time == null) invalid = true else found.add(time)
        }

        for (match in MERIDIEM_KOREAN_TIME.findAll(text)) {
            val minute = match.groupValues[MINUTE_GROUP].ifEmpty { "0" }
            record(match.range, parseMeridiemTime(match.groupValues[1], match.groupValues[2], minute))
        }
        for (match in MERIDIEM_COLON_TIME.findAll(text)) {
            if (claimed.none { it.first <= match.range.last && match.range.first <= it.last }) {
                val minute = match.groupValues[MINUTE_GROUP]
                record(match.range, parseMeridiemTime(match.groupValues[1], match.groupValues[2], minute))
            }
        }
        for (match in COLON_24H_TIME.findAll(text)) {
            if (claimed.none { it.first <= match.range.last && match.range.first <= it.last }) {
                record(match.range, parse24hTime(match.groupValues[1], match.groupValues[2], allowBare12Hour = true))
            }
        }
        for (match in BARE_KOREAN_TIME.findAll(text)) {
            if (claimed.none { it.first <= match.range.last && match.range.first <= it.last }) {
                val minute = match.groupValues[2].ifEmpty { "0" }
                record(match.range, parse24hTime(match.groupValues[1], minute, allowBare12Hour = false))
            }
        }
        return if (invalid) null else found.singleOrNull()
    }

    private fun parseMeridiemTime(
        meridiem: String,
        hourText: String,
        minuteText: String,
    ): LocalTime? {
        val hour = hourText.toIntOrNull()
        val minute = minuteText.toIntOrNull()
        val validHour = hour != null && hour in 1..NOON
        val validMinute = minute != null && minute in 0..MAX_MINUTE
        return if (!validHour || !validMinute) {
            null
        } else {
            val isPm = meridiem.equals("오후", ignoreCase = true) || meridiem.equals("PM", ignoreCase = true)
            val hour24 =
                when {
                    isPm && hour < NOON -> hour + NOON
                    !isPm && hour == NOON -> 0
                    else -> hour
                }
            LocalTime.of(hour24, minute)
        }
    }

    private fun parse24hTime(
        hourText: String,
        minuteText: String,
        allowBare12Hour: Boolean,
    ): LocalTime? {
        val hour = hourText.toIntOrNull()
        val minute = minuteText.toIntOrNull()
        val valid = hour != null && minute != null && hour in 0..MAX_HOUR && minute in 0..MAX_MINUTE
        // 오전·오후 표기와 선행 0이 없는 1~12시는 모호하므로 임의 확정하지 않는다.
        val ambiguous = !allowBare12Hour && hour != null && hour in 1..NOON && !hourText.startsWith('0')
        return if (!valid || ambiguous) null else LocalTime.of(hour, minute)
    }

    private fun extractHeadcount(text: String): Int? {
        val found = mutableSetOf<Int>()
        var invalid = false
        val matches = LABELED_HEADCOUNT.findAll(text) + INLINE_HEADCOUNT.findAll(text)
        for (match in matches) {
            val value = match.groupValues[1].toIntOrNull()
            if (value == null || value <= 0) {
                invalid = true
            } else {
                found.add(value)
            }
        }
        return if (invalid) null else found.singleOrNull()
    }
}
