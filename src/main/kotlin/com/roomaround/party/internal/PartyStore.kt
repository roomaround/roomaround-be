// 파티별 공통 행을 먼저 잠그고 참여자와 초대, 확정 예약을 같은 트랜잭션에서 조회한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.Invitation
import com.roomaround.party.Party
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.Reply
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

internal fun ResultSet.uuid(column: String): UUID = getObject(column, UUID::class.java)

private data class PartyHeader(
    val owner: MemberId,
    val capacity: Int,
    val expectedAt: Instant?,
    val disbandedAt: Instant?,
)

@Repository
internal class PartyStore(
    private val db: JdbcTemplate,
) {
    fun lock(id: PartyId): Party {
        val header =
            db
                .query(
                    "select owner_id,capacity,expected_at,disbanded_at from party where id=? for update",
                    { row, _ ->
                        PartyHeader(
                            MemberId(row.uuid("owner_id")),
                            row.getInt("capacity"),
                            row.getTimestamp("expected_at")?.toInstant(),
                            row.getTimestamp("disbanded_at")?.toInstant(),
                        )
                    },
                    id.value,
                ).singleOrNull() ?: throw PartyMissing()
        val members =
            db
                .queryForList(
                    "select member_id from participant where party_id=? and left_at is null",
                    UUID::class.java,
                    id.value,
                ).map { MemberId(checkNotNull(it)) }
                .toSet()
        return Party(id, header.owner, header.capacity, members, header.expectedAt, header.disbandedAt)
    }

    fun now(): Instant = checkNotNull(db.queryForObject("select clock_timestamp()", Timestamp::class.java)).toInstant()

    fun invitation(
        party: Party,
        id: UUID,
    ): Invitation =
        db
            .query(
                "select recipient_id,reply from invitation where id=? and party_id=?",
                { row, _ ->
                    val reply = row.getString("reply")?.let(Reply::valueOf)
                    Invitation(id, party.id, party.owner, MemberId(row.uuid("recipient_id")), reply)
                },
                id,
                party.id.value,
            ).single()

    fun invitationExpired(
        partyId: PartyId,
        id: UUID,
    ): Boolean =
        db.queryForObject(
            "select expired_at is not null from invitation where id=? and party_id=?",
            Boolean::class.java,
            id,
            partyId.value,
        ) == true

    fun booking(id: PartyId): Booking? =
        db
            .query(
                "select b.*,s.theme_id from booking b join selection s using(party_id) where party_id=?",
                { row, _ ->
                    val details =
                        BookingDetails(
                            row.getString("venue_name"),
                            row.getTimestamp("scheduled_at").toInstant(),
                            row.getObject("headcount", Int::class.javaObjectType),
                            row.getObject("duration_seconds", Int::class.javaObjectType),
                        )
                    Booking(id, ThemeId(row.uuid("theme_id")), details, row.uuid("revision"))
                },
                id.value,
            ).singleOrNull()
}
