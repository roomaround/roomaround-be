// 작성자별 요청 키를 기준으로 공개 글과 파티 후기 연결을 한 번만 저장한다.
package com.roomaround.community.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.community.Community
import com.roomaround.community.Post
import com.roomaround.community.PostDraft
import com.roomaround.community.ReportTarget
import com.roomaround.member.MemberId
import com.roomaround.party.Parties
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
    private val parties: Parties,
) : Community {
    override fun publish(
        actor: MemberId,
        draft: PostDraft,
        party: PartyId?,
    ): Post {
        val booking = party?.let { parties.reviewBooking(it, actor) }
        val id = UUID.randomUUID()
        val inserted =
            db.update(
                """insert into post(id,author_id,request_id,title,body) values (?,?,?,?,?)
               on conflict (author_id,request_id) do nothing""",
                id,
                actor.value,
                draft.requestId,
                draft.title,
                draft.body,
            )
        if (inserted == 1 && booking != null) {
            db.update(
                "insert into review(post_id,author_id,party_id,theme_id) values (?,?,?,?)",
                id,
                actor.value,
                booking.partyId.value,
                booking.themeId.value,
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
        require(saved.title == draft.title && saved.body == draft.body && saved.party == party)
        return saved
    }

    override fun find(id: UUID): Post? =
        db
            .query(
                "$POST_QUERY where p.id=?",
                { row, _ -> row.post() },
                id,
            ).singleOrNull()

    override fun reviews(theme: ThemeId): List<Post> =
        db.query(
            "$POST_QUERY where r.theme_id=?",
            { row, _ -> row.post() },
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

    override fun comment(
        actor: MemberId,
        postId: UUID,
        body: String,
    ) {
        require(body.isNotBlank())
        db.update("insert into post_comment(author_id,post_id,body) values (?,?,?)", actor.value, postId, body)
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
        )

    private companion object {
        const val POST_QUERY = "select p.*,r.party_id,r.theme_id from post p left join review r on p.id=r.post_id"
    }
}
