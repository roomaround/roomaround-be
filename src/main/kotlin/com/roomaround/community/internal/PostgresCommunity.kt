// 작성자별 요청 키를 기준으로 공개 글과 파티 후기 연결을 한 번만 저장한다.
package com.roomaround.community.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.community.Community
import com.roomaround.community.Post
import com.roomaround.community.PostDraft
import com.roomaround.community.ReportTarget
import com.roomaround.member.MemberId
import com.roomaround.party.BookingRef
import com.roomaround.party.Bookings
import com.roomaround.party.PartyId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

@Service
@Transactional
internal class PostgresCommunity(
    private val db: JdbcTemplate,
    private val bookings: Bookings,
) : Community {
    override fun publish(
        actor: MemberId,
        draft: PostDraft,
        ref: BookingRef?,
    ): Post {
        val party = ref?.partyId
        val booking = ref?.let { bookings.reviewBooking(it, actor) }
        require(party == null || draft.manualTheme == null)
        val theme = booking?.themeId ?: draft.manualTheme
        require((theme == null) == (draft.halfStars == null))
        val id = UUID.randomUUID()
        val inserted =
            db.update(
                """insert into post(id,author_id,request_id,title,body) values (?,?,?,?,?)
               on conflict (author_id,request_id) do nothing""",
                id,
                actor.value,
                draft.requestId,
                draft.title.trim(),
                draft.body.trim(),
            )
        if (inserted == 1 && theme != null) {
            db.update(
                "insert into review(post_id,author_id,party_id,theme_id,half_stars) values (?,?,?,?,?)",
                id,
                actor.value,
                party?.value,
                theme.value,
                draft.halfStars,
            )
        }
        val saved =
            db
                .query(
                    "$POST_QUERY where p.author_id=? and p.request_id=?",
                    { row, _ -> row.post() },
                    actor.value,
                    draft.requestId,
                ).single()
        require(saved.title == draft.title.trim() && saved.body == draft.body.trim())
        require(saved.party == party && saved.theme == theme && saved.halfStars == draft.halfStars)
        return saved
    }

    override fun find(id: UUID): Post? =
        db
            .query(
                "$POST_QUERY where p.id=? and p.deleted_at is null",
                { row, _ -> row.post() },
                id,
            ).singleOrNull()

    override fun reviews(theme: ThemeId): List<Post> =
        db.query(
            "$POST_QUERY where r.theme_id=? and p.deleted_at is null",
            { row, _ -> row.post() },
            theme.value,
        )

    override fun averageStars(theme: ThemeId): Double? =
        db.queryForObject(
            "select round(avg(half_stars))/2.0 from review where theme_id=?",
            Double::class.javaObjectType,
            theme.value,
        )

    override fun reviewed(
        actor: MemberId,
        party: PartyId,
    ): Boolean =
        db.queryForObject(
            "select exists(select 1 from review where author_id=? and party_id=?)",
            Boolean::class.java,
            actor.value,
            party.value,
        ) == true

    @Transactional(readOnly = true)
    override fun reviewedParties(
        actor: MemberId,
        parties: Set<PartyId>,
    ): Set<PartyId> {
        if (parties.isEmpty()) return emptySet()
        return db
            .query(
                "select party_id from review where author_id=? and party_id=any(?::uuid[])",
                { row, _ -> PartyId(row.getObject("party_id", UUID::class.java)) },
                actor.value,
                parties.map { it.value }.toTypedArray(),
            ).toSet()
    }

    override fun comment(
        actor: MemberId,
        postId: UUID,
        body: String,
    ) {
        val text = body.trim()
        require(text.codePointCount(0, text.length) in 1..MAX_COMMENT)
        db.update("insert into post_comment(author_id,post_id,body) values (?,?,?)", actor.value, postId, text)
    }

    override fun report(
        actor: MemberId,
        target: ReportTarget,
        reason: String,
    ) {
        require(reason.isNotBlank())
        db.update(
            "insert into report(reporter_id,post_id,member_id,reason) values (?,?,?,?)",
            actor.value,
            (target as? ReportTarget.Article)?.postId,
            (target as? ReportTarget.User)?.member?.value,
            reason,
        )
    }

    private fun ResultSet.post(): Post =
        Post(
            getObject("id", UUID::class.java),
            MemberId(getObject("author_id", UUID::class.java)),
            getString("title"),
            getString("body"),
            getObject("party_id", UUID::class.java)?.let(::PartyId),
            getObject("theme_id", UUID::class.java)?.let(::ThemeId),
            getObject("half_stars", Int::class.javaObjectType),
        )

    private companion object {
        const val MAX_COMMENT = 500
        const val POST_QUERY =
            "select p.*,r.party_id,r.theme_id,r.half_stars from post p left join review r on p.id=r.post_id"
    }
}
