// 회원 차단 상태를 PostgreSQL에 멱등 저장하고 서명 커서 목록과 양방향 차단 조회를 제공한다.
package com.roomaround.member.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.member.BlockedMemberMissing
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.SelfBlockNotAllowed
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@Service
internal class PostgresMemberBlocks(
    private val db: JdbcTemplate,
    private val namedDb: NamedParameterJdbcTemplate,
    private val cursors: CursorPages,
) : MemberBlocks {
    @Transactional
    override fun block(
        blocker: MemberId,
        target: MemberId,
    ) {
        if (blocker == target) throw SelfBlockNotAllowed()
        requireActiveBlocker(blocker)
        val activeTarget =
            db
                .query(
                    "select id from member_account where id = ? and auth_status = 'ACTIVE' for share",
                    { row, _ -> row.getObject("id", UUID::class.java) },
                    target.value,
                ).singleOrNull()
        if (activeTarget == null) throw BlockedMemberMissing()
        db.update(
            """insert into member_block(blocker_id, blocked_id)
               values (?, ?)
               on conflict (blocker_id, blocked_id) do nothing""",
            blocker.value,
            target.value,
        )
    }

    @Transactional
    override fun unblock(
        blocker: MemberId,
        target: MemberId,
    ) {
        requireActiveBlocker(blocker)
        db.update(
            "delete from member_block where blocker_id = ? and blocked_id = ?",
            blocker.value,
            target.value,
        )
    }

    @Transactional(readOnly = true)
    override fun blockedMembers(
        blocker: MemberId,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PublicMemberProfile> {
        val scope =
            CursorScope(
                target = TARGET,
                viewer = blocker.value,
                filters = emptyMap(),
                sort = SORT,
            )
        val page =
            cursors.page(
                request = CursorRequest(scope, cursor, limit),
                authorize = { requireActiveBlocker(blocker) },
                fetch = { after, size -> fetchBlocked(blocker, after, size) },
                position = { row -> CursorPosition(listOf(row.blockedAt.toString()), row.profile.id.toString()) },
            )
        return CursorPage(page.items.map { it.profile }, page.nextCursor)
    }

    @Transactional(readOnly = true)
    override fun isBlockedBetween(
        first: MemberId,
        second: MemberId,
    ): Boolean {
        if (first == second) return false
        return db
            .queryForObject(
                """select exists (
                       select 1 from member_block
                       where (blocker_id = ? and blocked_id = ?)
                          or (blocker_id = ? and blocked_id = ?)
                   )""",
                Boolean::class.java,
                first.value,
                second.value,
                second.value,
                first.value,
            ) ?: false
    }

    @Transactional(readOnly = true)
    override fun blockedRelations(member: MemberId): Set<MemberId> =
        db
            .queryForList(
                """select blocked_id as other_id from member_block where blocker_id = ?
                   union
                   select blocker_id as other_id from member_block where blocked_id = ?""",
                UUID::class.java,
                member.value,
                member.value,
            ).map { MemberId(checkNotNull(it)) }
            .toSet()

    @Transactional(readOnly = true)
    override fun blockedRelationsAmong(
        member: MemberId,
        candidates: Set<MemberId>,
    ): Set<MemberId> {
        val targetIds =
            candidates
                .asSequence()
                .filter { it != member }
                .map { it.value }
                .toList()
        if (targetIds.isEmpty()) return emptySet()
        return namedDb
            .queryForList(
                """select blocked_id as other_id from member_block
                   where blocker_id = :member and blocked_id in (:targets)
                   union
                   select blocker_id as other_id from member_block
                   where blocked_id = :member and blocker_id in (:targets)""",
                mapOf("member" to member.value, "targets" to targetIds),
                UUID::class.java,
            ).map { MemberId(checkNotNull(it)) }
            .toSet()
    }

    private fun fetchBlocked(
        blocker: MemberId,
        after: CursorPosition?,
        size: Int,
    ): List<BlockedRow> {
        if (after == null) {
            return db.query(
                """select m.id, m.nickname, m.avatar, b.blocked_at
                   from member_block b
                   join member_account m on m.id = b.blocked_id
                   where b.blocker_id = ? and m.auth_status = 'ACTIVE'
                   order by b.blocked_at desc, b.blocked_id desc
                   limit ?""",
                { row, _ -> row.toBlockedRow() },
                blocker.value,
                size,
            )
        }
        val afterTime =
            after.values
                .singleOrNull()
                ?.let { parseCursorInstant(it) }
                ?: throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")
        val afterId = parseCursorUuid(after.id)
        return db.query(
            """select m.id, m.nickname, m.avatar, b.blocked_at
               from member_block b
               join member_account m on m.id = b.blocked_id
               where b.blocker_id = ? and m.auth_status = 'ACTIVE'
                 and (b.blocked_at, b.blocked_id) < (?, ?)
               order by b.blocked_at desc, b.blocked_id desc
               limit ?""",
            { row, _ -> row.toBlockedRow() },
            blocker.value,
            OffsetDateTime.ofInstant(afterTime, ZoneOffset.UTC),
            afterId,
            size,
        )
    }

    private fun requireActiveBlocker(blocker: MemberId) {
        val active =
            db
                .query(
                    "select id from member_account where id = ? and auth_status = 'ACTIVE'",
                    { row, _ -> row.getObject("id", UUID::class.java) },
                    blocker.value,
                ).singleOrNull()
        if (active == null) throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
    }

    private companion object {
        const val TARGET = "member-blocks"
        const val SORT = "blocked_at:desc,blocked_id:desc"
    }
}

private data class BlockedRow(
    val profile: PublicMemberProfile,
    val blockedAt: Instant,
)

private fun ResultSet.toBlockedRow(): BlockedRow =
    BlockedRow(
        profile =
            PublicMemberProfile(
                id = getObject("id", UUID::class.java),
                nickname = getString("nickname"),
                avatarUrl = getString("avatar"),
            ),
        blockedAt = getObject("blocked_at", OffsetDateTime::class.java).toInstant(),
    )

private fun parseCursorInstant(raw: String): Instant =
    try {
        Instant.parse(raw)
    } catch (_: RuntimeException) {
        throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")
    }

private fun parseCursorUuid(raw: String): UUID =
    try {
        UUID.fromString(raw)
    } catch (_: IllegalArgumentException) {
        throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")
    }
