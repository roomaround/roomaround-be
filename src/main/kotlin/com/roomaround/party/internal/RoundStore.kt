// 추천 회차의 이력과 이전 후보, 경험한 테마, 집계 전의 표를 조회한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.PartyCriteria
import com.roomaround.party.PartyId
import com.roomaround.party.Recommendation
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementSetter
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.util.UUID

internal data class StoredRequest(
    val round: Recommendation,
    val previousRoundId: UUID?,
    val invalidated: Boolean,
)

@Repository
internal class RoundStore(
    private val db: JdbcTemplate,
) {
    fun isMember(
        id: PartyId,
        actor: MemberId,
    ): Boolean =
        db
            .queryForList(
                "select 1 from participant where party_id=? and member_id=? and left_at is null",
                Int::class.java,
                id.value,
                actor.value,
            ).isNotEmpty()

    fun byRequest(
        id: PartyId,
        request: UUID,
    ): StoredRequest? =
        db
            .query(
                "select id,previous_round_id,invalidated from recommendation where party_id=? and request_id=?",
                { row, _ ->
                    StoredRequest(
                        db.loadRound(row.uuid("id")),
                        row.getObject("previous_round_id", UUID::class.java),
                        row.getBoolean("invalidated"),
                    )
                },
                id.value,
                request,
            ).singleOrNull()

    fun find(
        id: PartyId,
        round: UUID,
    ): Recommendation? =
        db
            .queryForList(
                "select id from recommendation where party_id=? and id=? and not invalidated",
                UUID::class.java,
                id.value,
                round,
            ).singleOrNull()
            ?.let { db.loadRound(checkNotNull(it)) }

    fun page(
        id: PartyId,
        after: UUID?,
        size: Int,
    ): List<Recommendation> {
        val ids =
            if (after == null) {
                db.queryForList(
                    "select id from recommendation where party_id=? and not invalidated order by revision desc limit ?",
                    UUID::class.java,
                    id.value,
                    size,
                )
            } else {
                db.queryForList(
                    """select id from recommendation where party_id=? and not invalidated
                       and revision < (select revision from recommendation where party_id=? and id=?)
                       order by revision desc limit ?""",
                    UUID::class.java,
                    id.value,
                    id.value,
                    after,
                    size,
                )
            }
        return ids.map { db.loadRound(checkNotNull(it)) }
    }

    fun shown(id: PartyId): Set<ThemeId> =
        db
            .queryForList(
                """select c.theme_id from candidate c join recommendation r on r.id=c.round_id
                   where r.party_id=? and not r.invalidated""",
                UUID::class.java,
                id.value,
            ).map { ThemeId(checkNotNull(it)) }
            .toSet()

    fun criteria(id: PartyId): PartyCriteria =
        db
            .query("select regions,genres,difficulties from party where id=?", { row, _ -> row.criteria() }, id.value)
            .single()

    // 확정 예약의 테마 중 종료 확인을 했거나 알려진 종료 시각이 지난 참여자의 경험만 포함한다.
    fun played(members: Collection<MemberId>): Set<ThemeId> {
        if (members.isEmpty()) return emptySet()
        val marks = members.joinToString(",") { "?" }
        return db
            .query(
                """select distinct s.theme_id from selection s
                   join party pt on pt.id=s.party_id
                   join booking b on b.party_id=s.party_id
                   join participant p on p.party_id=s.party_id
                   where p.member_id in ($marks) and (
                     exists (select 1 from play_completion c where c.party_id=s.party_id and c.member_id=p.member_id)
                     or (b.duration_seconds is not null
                         and b.scheduled_at + b.duration_seconds * interval '1 second' <= clock_timestamp()
                         and (p.left_at is null
                              or p.left_at >= b.scheduled_at + b.duration_seconds * interval '1 second')
                         and not exists (
                              select 1 from booking_exclusion e
                              where e.party_id=s.party_id
                                and e.revision=b.revision
                                and e.member_id=p.member_id)
                         and (pt.disbanded_at is null
                              or pt.disbanded_at >= b.scheduled_at + b.duration_seconds * interval '1 second')))""",
                PreparedStatementSetter { ps ->
                    members.forEachIndexed { index, member -> ps.setObject(index + 1, member.value) }
                },
                RowMapper { row, _ -> ThemeId(row.uuid("theme_id")) },
            ).toSet()
    }

    fun tally(round: UUID): Map<ThemeId, Int> =
        db
            .query(
                "select theme_id,count(*) as votes from ballot where round_id=? group by theme_id",
                { row, _ -> ThemeId(row.uuid("theme_id")) to row.getInt("votes") },
                round,
            ).toMap()

    fun vote(
        round: UUID,
        member: MemberId,
    ): ThemeId? =
        db
            .queryForList(
                "select theme_id from ballot where round_id=? and member_id=?",
                UUID::class.java,
                round,
                member.value,
            ).singleOrNull()
            ?.let(::ThemeId)

    fun electors(round: UUID): Int =
        checkNotNull(
            db.queryForObject(
                "select count(*) from elector where round_id=? and excluded_at is null",
                Int::class.java,
                round,
            ),
        )
}

private fun JdbcTemplate.loadRound(round: UUID): Recommendation =
    Recommendation(
        round,
        queryForList(
            "select theme_id from candidate where round_id=? order by position,theme_id",
            UUID::class.java,
            round,
        ).map { ThemeId(checkNotNull(it)) },
    )
