// 비공개 플레이 기록의 파티 연동, 직접 입력, 커서 조회, 수정과 삭제 유스케이스를 실행한다.
package com.roomaround.play.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.catalog.Catalog
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRef
import com.roomaround.party.Bookings
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyMissing
import com.roomaround.play.FuturePlayTime
import com.roomaround.play.ManualRecordCommand
import com.roomaround.play.ManualRecordDetails
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecord
import com.roomaround.play.PlayRecordAlreadyExists
import com.roomaround.play.PlayRecordConflict
import com.roomaround.play.PlayRecordManagement
import com.roomaround.play.PlayRecordMissing
import com.roomaround.play.PlayRecordNotFinished
import com.roomaround.play.PlayRecords
import com.roomaround.play.PossibleDuplicateRecord
import com.roomaround.play.RecordEditCommand
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
@Transactional
internal class PostgresPlayRecordManagement(
    private val bookings: Bookings,
    private val catalog: Catalog,
    private val pages: CursorPages,
    private val records: PlayRecords,
    private val store: PlayRecordStore,
) : PlayRecordManagement {
    override fun recordParty(
        actor: MemberId,
        ref: BookingRef,
        requestId: UUID,
        performance: Performance,
    ): PlayRecord {
        val booking = loadReviewableBooking(ref, actor)
        store.lockMember(actor)
        val resolved = performance.resolve(booking.details.durationSeconds)
        val themeName = catalog.theme(booking.themeId)?.name ?: booking.details.venueName
        val id = UUID.randomUUID()
        val truncated = booking.details.copy(scheduledAt = booking.details.scheduledAt.truncatedTo(ChronoUnit.MICROS))
        val inserted =
            store.insert(
                NewPlayRecordRow(
                    id = id,
                    actor = actor,
                    party = ref.partyId,
                    themeId = booking.themeId,
                    themeName = themeName,
                    details = truncated,
                    performance = resolved,
                    requestId = requestId,
                ),
                ignoreConflict = true,
            )
        return if (inserted == 1) {
            store.findById(actor, id) ?: throw PlayRecordConflict()
        } else {
            resolvePartyConflict(actor, ref, requestId, resolved)
        }
    }

    override fun recordManual(
        actor: MemberId,
        command: ManualRecordCommand,
    ): PlayRecord {
        val details = command.details
        require(details.themeId == null || catalog.theme(details.themeId) != null)
        val resolved = command.performance.resolve(details.durationSeconds)
        val playedAt = details.playedAt.truncatedTo(ChronoUnit.MICROS)
        if (playedAt > store.now()) throw FuturePlayTime()

        store.lockMember(actor)
        val existing = store.findByRequest(actor, command.requestId)
        val result =
            if (existing != null) {
                verifyManualRetry(existing, details, playedAt, resolved)
            } else {
                insertManual(actor, command, playedAt, resolved)
            }
        return result
    }

    @Transactional(readOnly = true)
    override fun page(
        actor: MemberId,
        escaped: Boolean?,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PlayRecord> {
        val filters = escaped?.let { mapOf("escaped" to listOf(it.toString())) }.orEmpty()
        val scope = CursorScope("members/me/records", actor.value, filters, "playedAt:desc,id:desc")
        return pages.page(
            CursorRequest(scope, cursor, limit),
            authorize = {},
            fetch = { after, size -> store.fetchPage(actor, escaped, after, size) },
            position = { CursorPosition(listOf(it.details.scheduledAt.toString()), it.id.toString()) },
        )
    }

    @Transactional(readOnly = true)
    override fun get(
        actor: MemberId,
        recordId: UUID,
    ): PlayRecord = store.findById(actor, recordId) ?: throw PlayRecordMissing()

    override fun edit(
        actor: MemberId,
        recordId: UUID,
        command: RecordEditCommand,
    ): PlayRecord {
        store.lockMember(actor)
        val existing = store.findById(actor, recordId, forUpdate = true) ?: throw PlayRecordMissing()
        if (existing.party != null && command.manualDetails != null) throw PlayRecordConflict()
        val manual = command.manualDetails
        if (manual == null) {
            val resolved = command.performance.resolve(existing.details.durationSeconds)
            store.updatePerformance(actor, recordId, resolved)
        } else {
            updateManualRecord(actor, recordId, manual, command)
        }
        return store.findById(actor, recordId) ?: throw PlayRecordMissing()
    }

    override fun delete(
        actor: MemberId,
        recordId: UUID,
    ) {
        if (store.delete(actor, recordId) != 1) throw PlayRecordMissing()
    }

    private fun loadReviewableBooking(
        ref: BookingRef,
        actor: MemberId,
    ): Booking =
        try {
            bookings.reviewBooking(ref, actor)
        } catch (_: PartyConflict) {
            throw PlayRecordNotFinished()
        } catch (failure: PartyMissing) {
            throw failure
        } catch (_: IllegalArgumentException) {
            throw PartyMissing()
        }

    private fun resolvePartyConflict(
        actor: MemberId,
        ref: BookingRef,
        requestId: UUID,
        resolved: Performance,
    ): PlayRecord {
        val byRequest = store.findByRequest(actor, requestId)
        if (byRequest != null && byRequest.party == ref.partyId && byRequest.performance == resolved) {
            return byRequest
        }
        val failure =
            if (byRequest == null && records.hasPartyRecord(actor, ref.partyId)) {
                PlayRecordAlreadyExists()
            } else {
                PlayRecordConflict()
            }
        throw failure
    }

    private fun insertManual(
        actor: MemberId,
        command: ManualRecordCommand,
        playedAt: Instant,
        resolved: Performance,
    ): PlayRecord {
        val details = command.details
        if (!command.duplicateConfirmed && store.hasSimilarRecord(actor, details, playedAt, excludeId = null)) {
            throw PossibleDuplicateRecord()
        }
        val id = UUID.randomUUID()
        val inserted =
            store.insert(
                NewPlayRecordRow(
                    id = id,
                    actor = actor,
                    party = null,
                    themeId = details.themeId,
                    themeName = details.themeName,
                    details = BookingDetails(details.venueName, playedAt, details.headcount, details.durationSeconds),
                    performance = resolved,
                    requestId = command.requestId,
                ),
                ignoreConflict = true,
            )
        val loaded =
            if (inserted == 1) {
                store.findById(actor, id)
            } else {
                store.findByRequest(actor, command.requestId)?.let {
                    verifyManualRetry(it, details, playedAt, resolved)
                }
            }
        return loaded ?: throw PlayRecordConflict()
    }

    private fun updateManualRecord(
        actor: MemberId,
        recordId: UUID,
        manual: ManualRecordDetails,
        command: RecordEditCommand,
    ) {
        require(manual.themeId == null || catalog.theme(manual.themeId) != null)
        val resolved = command.performance.resolve(manual.durationSeconds)
        val playedAt = manual.playedAt.truncatedTo(ChronoUnit.MICROS)
        if (playedAt > store.now()) throw FuturePlayTime()
        if (!command.duplicateConfirmed && store.hasSimilarRecord(actor, manual, playedAt, excludeId = recordId)) {
            throw PossibleDuplicateRecord()
        }
        store.updateManual(actor, recordId, manual, playedAt, resolved)
    }
}

private fun verifyManualRetry(
    existing: PlayRecord,
    details: ManualRecordDetails,
    playedAt: Instant,
    resolved: Performance,
): PlayRecord {
    val same =
        existing.party == null &&
            existing.themeId == details.themeId &&
            existing.themeName == details.themeName &&
            existing.details.venueName == details.venueName &&
            existing.details.scheduledAt == playedAt &&
            existing.details.headcount == details.headcount &&
            existing.details.durationSeconds == details.durationSeconds &&
            existing.performance == resolved
    if (!same) throw PlayRecordConflict()
    return existing
}
