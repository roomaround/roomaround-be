// 방장 권한을 확인하고 저장 없이 예약 안내문에서 초안을 추출한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.BookingDraft
import com.roomaround.party.BookingDraftParser
import com.roomaround.party.BookingPreviews
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional(readOnly = true)
internal class PostgresBookingPreviews(
    private val db: JdbcTemplate,
) : BookingPreviews {
    override fun preview(
        id: PartyId,
        actor: MemberId,
        text: String,
    ): BookingDraft {
        val row =
            db
                .query(
                    """
                    select p.owner_id,
                           exists(select 1 from participant m where m.party_id = p.id and m.member_id = ? and m.left_at is null) as member
                    from party p
                    where p.id = ?
                    """.trimIndent(),
                    { rs, _ -> rs.getObject("owner_id", UUID::class.java) to rs.getBoolean("member") },
                    actor.value,
                    id.value,
                ).singleOrNull() ?: throw PartyMissing()
        val (ownerId, isMember) = row
        if (!isMember) throw PartyMissing()
        if (MemberId(ownerId) != actor) throw OwnerRequired()
        return BookingDraftParser.parse(text)
    }
}
