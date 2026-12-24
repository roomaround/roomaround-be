// 비공개 플레이 기록 테이블의 조회, 잠금, 유사 중복 확인과 갱신 SQL을 담당한다.
package com.roomaround.play.internal

import com.roomaround.api.CursorPosition
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingDetails
import com.roomaround.party.PartyId
import com.roomaround.play.ManualRecordDetails
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecord
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

internal data class NewPlayRecordRow(
    val id: UUID,
    val actor: MemberId,
    val party: PartyId?,
    val themeId: ThemeId?,
    val themeName: String?,
    val details: BookingDetails,
    val performance: Performance,
    val requestId: UUID?,
)

@Component
internal class PlayRecordStore(
    private val db: JdbcTemplate,
) {
    fun now(): Instant = checkNotNull(db.queryForObject("select clock_timestamp()", Timestamp::class.java)).toInstant()

    fun insert(
        row: NewPlayRecordRow,
        ignoreConflict: Boolean = false,
    ): Int {
        val conflict = if (ignoreConflict) " on conflict do nothing" else ""
        return db.update(
            """insert into play_record(
                   id,member_id,party_id,theme_id,theme_name,venue_name,played_at,headcount,
                   elapsed_seconds,remaining_seconds,hints,escaped,duration_seconds,request_id
               ) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?)$conflict""",
            row.id,
            row.actor.value,
            row.party?.value,
            row.themeId?.value,
            row.themeName,
            row.details.venueName,
            Timestamp.from(row.details.scheduledAt),
            row.details.headcount,
            row.performance.elapsedSeconds,
            row.performance.remainingSeconds,
            row.performance.hints,
            row.performance.escaped,
            row.details.durationSeconds,
            row.requestId,
        )
    }

    fun updatePerformance(
        actor: MemberId,
        recordId: UUID,
        performance: Performance,
    ) {
        db.update(
            """update play_record
               set elapsed_seconds=?, remaining_seconds=?, hints=?, escaped=?
               where id=? and member_id=?""",
            performance.elapsedSeconds,
            performance.remainingSeconds,
            performance.hints,
            performance.escaped,
            recordId,
            actor.value,
        )
    }

    fun updateManual(
        actor: MemberId,
        recordId: UUID,
        details: ManualRecordDetails,
        playedAt: Instant,
        performance: Performance,
    ) {
        db.update(
            """update play_record
               set theme_id=?, theme_name=?, venue_name=?, played_at=?, headcount=?, duration_seconds=?,
                   elapsed_seconds=?, remaining_seconds=?, hints=?, escaped=?
               where id=? and member_id=?""",
            details.themeId?.value,
            details.themeName,
            details.venueName,
            Timestamp.from(playedAt),
            details.headcount,
            details.durationSeconds,
            performance.elapsedSeconds,
            performance.remainingSeconds,
            performance.hints,
            performance.escaped,
            recordId,
            actor.value,
        )
    }

    fun delete(
        actor: MemberId,
        recordId: UUID,
    ): Int = db.update("delete from play_record where id=? and member_id=?", recordId, actor.value)

    fun lockMember(actor: MemberId) {
        db.query(
            "select pg_advisory_xact_lock(hashtextextended('play_record:' || ?::text, 0))",
            { _, _ -> },
            actor.value.toString(),
        )
    }

    fun findById(
        actor: MemberId,
        recordId: UUID,
        forUpdate: Boolean = false,
    ): PlayRecord? {
        val targetId =
            if (forUpdate) {
                db
                    .query(
                        "select id from play_record where id=? and member_id=? for update",
                        { row, _ -> row.getObject("id", UUID::class.java) },
                        recordId,
                        actor.value,
                    ).singleOrNull()
            } else {
                recordId
            }
        return targetId?.let {
            db
                .query("$SELECT_RECORD where r.id=? and r.member_id=?", ::mapPlayRecord, it, actor.value)
                .singleOrNull()
        }
    }

    fun findByRequest(
        actor: MemberId,
        requestId: UUID,
    ): PlayRecord? =
        db
            .query("$SELECT_RECORD where r.member_id=? and r.request_id=?", ::mapPlayRecord, actor.value, requestId)
            .singleOrNull()

    fun hasSimilarRecord(
        actor: MemberId,
        details: ManualRecordDetails,
        playedAt: Instant,
        excludeId: UUID?,
    ): Boolean {
        val normTheme = normalizeRecordName(details.themeName)
        val normVenue = normalizeRecordName(details.venueName)
        return db.queryForObject(
            """select exists(
                   select 1 from play_record r
                   left join selection s on s.party_id=r.party_id
                   left join theme t on t.id=coalesce(r.theme_id, s.theme_id)
                   where r.member_id=?
                     and (?::uuid is null or r.id <> ?)
                     and (r.played_at at time zone 'Asia/Seoul')::date = (?::timestamptz at time zone 'Asia/Seoul')::date
                     and (
                         (?::uuid is not null and coalesce(r.theme_id, s.theme_id) = ?)
                         or (
                             lower(regexp_replace(btrim(coalesce(r.theme_name, t.name, '')), '\s+', ' ', 'g')) = ?
                             and lower(regexp_replace(btrim(r.venue_name), '\s+', ' ', 'g')) = ?
                         )
                     )
               )""",
            Boolean::class.java,
            actor.value,
            excludeId,
            excludeId,
            Timestamp.from(playedAt),
            details.themeId?.value,
            details.themeId?.value,
            normTheme,
            normVenue,
        ) == true
    }

    fun fetchPage(
        actor: MemberId,
        escaped: Boolean?,
        after: CursorPosition?,
        size: Int,
    ): List<PlayRecord> {
        val time = after?.let { Timestamp.from(Instant.parse(it.values.single())) }
        val afterId = after?.let { UUID.fromString(it.id) }
        return db.query(
            """$SELECT_RECORD
               where r.member_id=?
                 and (?::boolean is null or r.escaped=?)
                 and (?::timestamptz is null or (r.played_at, r.id) < (?, ?))
               order by r.played_at desc, r.id desc
               limit ?""",
            ::mapPlayRecord,
            actor.value,
            escaped,
            escaped,
            time,
            time,
            afterId,
            size,
        )
    }

    private companion object {
        const val SELECT_RECORD =
            """select r.id, r.party_id, r.venue_name, r.played_at, r.headcount, r.duration_seconds,
                      r.elapsed_seconds, r.remaining_seconds, r.hints, r.escaped,
                      coalesce(r.theme_id, s.theme_id) as resolved_theme_id,
                      coalesce(r.theme_name, t.name) as resolved_theme_name
               from play_record r
               left join selection s on s.party_id=r.party_id
               left join theme t on t.id=coalesce(r.theme_id, s.theme_id)"""
    }
}

private val RECORD_WHITESPACE = Regex("\\s+")

private fun normalizeRecordName(value: String): String = value.trim().replace(RECORD_WHITESPACE, " ").lowercase()

private fun mapPlayRecord(
    row: ResultSet,
    ignored: Int,
): PlayRecord {
    val details =
        BookingDetails(
            row.getString("venue_name"),
            row.getTimestamp("played_at").toInstant(),
            row.getObject("headcount", Int::class.javaObjectType),
            row.getObject("duration_seconds", Int::class.javaObjectType),
        )
    val performance =
        Performance(
            row.getObject("elapsed_seconds", Int::class.javaObjectType),
            row.getObject("remaining_seconds", Int::class.javaObjectType),
            row.getInt("hints"),
            row.getObject("escaped", Boolean::class.javaObjectType),
        )
    val themeId = row.getObject("resolved_theme_id", UUID::class.java)?.let(::ThemeId)
    val themeName = row.getString("resolved_theme_name") ?: details.venueName
    return PlayRecord(
        id = row.getObject("id", UUID::class.java),
        party = row.getObject("party_id", UUID::class.java)?.let(::PartyId),
        details = details,
        performance = performance,
        themeId = themeId,
        themeName = themeName,
    )
}
