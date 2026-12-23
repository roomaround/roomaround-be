// 추천 회차별 후보와 투표권을 복원하고 종료된 결과를 한 번만 기록한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.PartyId
import com.roomaround.party.PollClosure
import com.roomaround.party.PollResult
import com.roomaround.party.Recommendation
import com.roomaround.party.ThemePoll
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
internal class PollStore(
    private val db: JdbcTemplate,
) {
    fun latest(id: PartyId): Recommendation? {
        val round =
            db
                .queryForList(
                    // V6에는 invalidated 열이 없으므로 기존 행은 유효한 회차로 읽는다.
                    """select id from recommendation r where party_id=?
                       and not coalesce((to_jsonb(r)->>'invalidated')::boolean,false)
                       order by revision desc limit 1""",
                    UUID::class.java,
                    id.value,
                ).singleOrNull() ?: return null
        val themes =
            db
                .queryForList(
                    "select theme_id from candidate where round_id=? order by position,theme_id",
                    UUID::class.java,
                    round,
                ).map { ThemeId(checkNotNull(it)) }
        return Recommendation(round, themes)
    }

    fun createRound(
        id: PartyId,
        round: Recommendation,
        requestId: UUID? = null,
        previousRoundId: UUID? = null,
    ): Recommendation {
        db.update(
            "insert into recommendation(id,party_id,request_id,previous_round_id) values (?,?,?,?)",
            round.roundId,
            id.value,
            requestId,
            previousRoundId,
        )
        round.candidates.forEachIndexed { index, theme ->
            db.update(
                "insert into candidate(round_id,theme_id,position) values (?,?,?)",
                round.roundId,
                theme.value,
                index + 1,
            )
        }
        return round
    }

    fun start(
        id: PartyId,
        roundId: UUID,
        direct: Boolean,
    ) {
        db.update(
            "insert into poll(party_id,round_id,status,started_at) values (?,?,'VOTING',clock_timestamp())",
            id.value,
            roundId,
        )
        if (direct) return
        db.update(
            """insert into elector(party_id,round_id,member_id)
               select party_id,?,member_id from participant where party_id=? and left_at is null""",
            roundId,
            id.value,
        )
    }

    fun load(
        round: Recommendation,
        expectedAt: Instant?,
    ): ThemePoll? {
        val state =
            db
                .query(
                    """select p.started_at,p.status,p.selected_theme_id as theme_id from poll p
               where p.round_id=?""",
                    { row, _ ->
                        Triple(
                            row.getTimestamp("started_at").toInstant(),
                            row.getString("status"),
                            row.getObject("theme_id", UUID::class.java)?.let(::ThemeId),
                        )
                    },
                    round.roundId,
                ).singleOrNull() ?: return null
        val votes =
            db
                .query(
                    """select e.member_id,b.theme_id from elector e left join ballot b using (round_id,member_id)
               where e.round_id=? and e.excluded_at is null""",
                    { row, _ ->
                        val theme = row.getObject("theme_id", UUID::class.java)?.let(::ThemeId)
                        MemberId(row.uuid("member_id")) to theme
                    },
                    round.roundId,
                ).toMap()
        val (started, status, selected) = state
        return ThemePoll(
            round,
            votes.keys,
            started,
            votes
                .mapNotNull { (k, v) ->
                    v?.let { k to it }
                }.toMap(),
            PollClosure(status != "VOTING", selected),
            expectedAt,
        )
    }

    fun finish(
        round: Recommendation,
        result: PollResult,
    ) {
        val status =
            when (result) {
                PollResult.Voting -> return
                PollResult.Invalid -> "INVALID"
                is PollResult.Tie -> "TIE"
                is PollResult.Selected -> "SELECTED"
            }
        val changed =
            db.update(
                """update poll set status=?,selected_theme_id=?
                   where round_id=? and status in ('VOTING','TIE') and status<>?""",
                status,
                (result as? PollResult.Selected)?.themeId?.value,
                round.roundId,
                status,
            )
        if (changed == 1 && result is PollResult.Selected) {
            db.update(
                """insert into selection(party_id,round_id,theme_id)
                   select party_id,round_id,? from poll where round_id=?""",
                result.themeId.value,
                round.roundId,
            )
        }
    }
}
