// 파티 잠금과 차단 경계 안에서 닉네임 검색, 지명 초대, 목록·상세 조회와 응답을 처리한다.
package com.roomaround.party.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.party.AlreadyJoined
import com.roomaround.party.DirectInvitations
import com.roomaround.party.Invitation
import com.roomaround.party.InvitationAccessDenied
import com.roomaround.party.InvitationAlreadyPending
import com.roomaround.party.InvitationCursorInvalid
import com.roomaround.party.InvitationExpired
import com.roomaround.party.InvitationExpiresReason
import com.roomaround.party.InvitationMissing
import com.roomaround.party.InvitationRecipientRequired
import com.roomaround.party.InvitationStatus
import com.roomaround.party.InvitationView
import com.roomaround.party.InviteeMissing
import com.roomaround.party.OwnerRequired
import com.roomaround.party.Party
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyFull
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.Reply
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
internal class PostgresDirectInvitations(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val blocks: MemberBlocks,
    private val cursors: CursorPages,
    private val quota: InvitationSearchQuota,
    private val events: ApplicationEventPublisher,
) : DirectInvitations {
    @Transactional(readOnly = true)
    override fun findInvitee(
        partyId: PartyId,
        actor: MemberId,
        nickname: String,
    ): PublicMemberProfile {
        require(nickname.isNotBlank() && '\u0000' !in nickname && nickname.length <= MAX_NICKNAME_LENGTH)
        val party = loadPartyContext(partyId)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        quota.check(actor)
        val candidate =
            db
                .query(
                    """select id, nickname, avatar from member_account
                       where auth_status = 'ACTIVE'
                         and lower(nickname collate "C") = lower(cast(? as text) collate "C")""",
                    { row, _ ->
                        PublicMemberProfile(
                            id = row.uuid("id"),
                            nickname = row.getString("nickname"),
                            avatarUrl = row.getString("avatar"),
                        )
                    },
                    nickname,
                ).singleOrNull() ?: throw InviteeMissing()
        if (blocks.isBlockedBetween(actor, MemberId(candidate.id))) throw InviteeMissing()
        return candidate
    }

    @Transactional
    override fun invite(
        partyId: PartyId,
        actor: MemberId,
        recipient: MemberId,
    ): InvitationView {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        party.requireActive()
        val activeRecipient =
            db.queryForObject(
                "select exists(select 1 from member_account where id = ? and auth_status = 'ACTIVE')",
                Boolean::class.java,
                recipient.value,
            ) == true
        if (!activeRecipient) throw InviteeMissing()
        if (blocks.isBlockedBetween(actor, recipient)) throw InviteeMissing()
        if (recipient in party.members) throw AlreadyJoined()
        val now = parties.now()
        val meta = loadPartyMeta(partyId)
        if (meta.started || party.expired(now)) throw PartyConflict()
        if (party.full) throw PartyFull()
        val alreadyPending =
            db.queryForObject(
                """select exists(
                       select 1 from invitation
                       where party_id = ? and recipient_id = ? and reply is null
                   )""",
                Boolean::class.java,
                partyId.value,
                recipient.value,
            ) == true
        if (alreadyPending) throw InvitationAlreadyPending()
        val invitation = Invitation(UUID.randomUUID(), partyId, actor, recipient)
        db.update(
            "insert into invitation(id, party_id, recipient_id) values (?, ?, ?)",
            invitation.id,
            partyId.value,
            recipient.value,
        )
        events.publishEvent(invitation)
        return InvitationView(
            id = invitation.id,
            party = partyId,
            sender = actor,
            recipient = recipient,
            status = InvitationStatus.PENDING,
            expiresReason = null,
            partyName = meta.name,
            expectedAt = party.expectedAt,
            vacancies = party.vacancies,
        )
    }

    @Transactional(readOnly = true)
    override fun listForParty(
        partyId: PartyId,
        actor: MemberId,
        cursor: String?,
        limit: Int?,
    ): CursorPage<InvitationView> {
        lateinit var context: PartyContext
        val scope =
            CursorScope(
                target = LIST_TARGET,
                viewer = actor.value,
                filters = mapOf("partyId" to listOf(partyId.value.toString())),
                sort = LIST_SORT,
            )
        return cursors.page(
            request = CursorRequest(scope, cursor, limit),
            authorize = {
                context = loadPartyContext(partyId)
                if (actor !in context.members) throw PartyMissing()
                if (actor != context.owner) throw OwnerRequired()
            },
            fetch = { after, size -> fetchPartyInvitations(context, after, size) },
            position = { item -> CursorPosition(emptyList(), item.id.toString()) },
        )
    }

    @Transactional(readOnly = true)
    override fun get(
        invitationId: UUID,
        actor: MemberId,
    ): InvitationView {
        val row = findInvitationRow(invitationId) ?: throw InvitationMissing()
        val context = loadPartyContext(row.partyId)
        if (actor != context.owner && actor != row.recipient) throw InvitationAccessDenied()
        return row.toView(context)
    }

    @Transactional
    override fun reply(
        invitationId: UUID,
        actor: MemberId,
        reply: Reply,
    ): InvitationView {
        val partyId =
            db
                .query(
                    "select party_id from invitation where id = ?",
                    { row, _ -> PartyId(row.uuid("party_id")) },
                    invitationId,
                ).singleOrNull() ?: throw InvitationMissing()
        val party = parties.lock(partyId)
        val original = parties.invitation(party, invitationId)
        if (actor != original.recipient) throw InvitationRecipientRequired()
        val now = parties.now()
        val meta = loadPartyMeta(partyId)
        if (original.reply != null) {
            if (original.reply == reply) {
                return InvitationView(
                    id = original.id,
                    party = partyId,
                    sender = party.owner,
                    recipient = original.recipient,
                    status = original.reply.toInvitationStatus(),
                    expiresReason = null,
                    partyName = meta.name,
                    expectedAt = party.expectedAt,
                    vacancies = party.vacancies,
                )
            }
            throw PartyConflict()
        }
        val expiresReason =
            resolveExpiresReason(
                party,
                parties.invitationExpired(partyId, invitationId),
                meta.started,
                original.recipient,
                now,
            )
        if (expiresReason != null) throw expiresReason.toFailure()
        if (reply == Reply.ACCEPTED) {
            if (blocks.isBlockedBetween(party.owner, actor)) throw PartyConflict()
            upsertParticipant(partyId, actor)
        }
        db.update("update invitation set reply = ? where id = ?", reply.name, invitationId)
        val updated = original.copy(reply = reply)
        events.publishEvent(updated)
        val vacancies = if (reply == Reply.ACCEPTED) (party.vacancies - 1).coerceAtLeast(0) else party.vacancies
        return InvitationView(
            id = updated.id,
            party = partyId,
            sender = party.owner,
            recipient = updated.recipient,
            status = reply.toInvitationStatus(),
            expiresReason = null,
            partyName = meta.name,
            expectedAt = party.expectedAt,
            vacancies = vacancies,
        )
    }

    private fun fetchPartyInvitations(
        context: PartyContext,
        after: CursorPosition?,
        size: Int,
    ): List<InvitationView> {
        val rows =
            if (after == null) {
                db.query(
                    """select id, party_id, recipient_id, reply, expired_at is not null as expired
                       from invitation
                       where party_id = ?
                       order by id desc
                       limit ?""",
                    { row, _ ->
                        InvitationRow(
                            id = row.uuid("id"),
                            partyId = PartyId(row.uuid("party_id")),
                            recipient = MemberId(row.uuid("recipient_id")),
                            reply = row.getString("reply")?.let(Reply::valueOf),
                            expired = row.getBoolean("expired"),
                        )
                    },
                    context.id.value,
                    size,
                )
            } else {
                val afterId = parseCursorUuid(after.id)
                db.query(
                    """select id, party_id, recipient_id, reply, expired_at is not null as expired
                       from invitation
                       where party_id = ? and id < ?
                       order by id desc
                       limit ?""",
                    { row, _ ->
                        InvitationRow(
                            id = row.uuid("id"),
                            partyId = PartyId(row.uuid("party_id")),
                            recipient = MemberId(row.uuid("recipient_id")),
                            reply = row.getString("reply")?.let(Reply::valueOf),
                            expired = row.getBoolean("expired"),
                        )
                    },
                    context.id.value,
                    afterId,
                    size,
                )
            }
        return rows.map { it.toView(context) }
    }

    private fun findInvitationRow(invitationId: UUID): InvitationRow? =
        db
            .query(
                """select id, party_id, recipient_id, reply, expired_at is not null as expired
                   from invitation where id = ?""",
                { row, _ ->
                    InvitationRow(
                        id = row.uuid("id"),
                        partyId = PartyId(row.uuid("party_id")),
                        recipient = MemberId(row.uuid("recipient_id")),
                        reply = row.getString("reply")?.let(Reply::valueOf),
                        expired = row.getBoolean("expired"),
                    )
                },
                invitationId,
            ).singleOrNull()

    private fun upsertParticipant(
        partyId: PartyId,
        actor: MemberId,
    ) {
        db.update(
            """insert into participant(party_id, member_id, left_at) values (?, ?, null)
               on conflict (party_id, member_id) do update set left_at = null""",
            partyId.value,
            actor.value,
        )
    }

    private fun loadPartyMeta(partyId: PartyId): PartyMeta =
        db
            .query(
                """select p.name,
                          (exists(
                               select 1 from poll v
                               join recommendation r on r.id = v.round_id
                               where r.party_id = p.id and not r.invalidated
                           )
                           or exists(select 1 from selection where party_id = p.id)
                           or exists(select 1 from booking where party_id = p.id)) as started
                   from party p where p.id = ?""",
                { row, _ -> PartyMeta(row.getString("name"), row.getBoolean("started")) },
                partyId.value,
            ).singleOrNull() ?: throw PartyMissing()

    private fun loadPartyContext(partyId: PartyId): PartyContext =
        db
            .query(
                """select p.owner_id,
                          p.capacity,
                          p.name,
                          p.expected_at,
                          p.disbanded_at is not null as disbanded,
                          clock_timestamp() as now_ts,
                          (exists(
                               select 1 from poll v
                               join recommendation r on r.id = v.round_id
                               where r.party_id = p.id and not r.invalidated
                           )
                           or exists(select 1 from selection where party_id = p.id)
                           or exists(select 1 from booking where party_id = p.id)) as started,
                          array(select member_id from participant where party_id = p.id and left_at is null) as members
                   from party p where p.id = ?""",
                { row, _ ->
                    val members =
                        (row.getArray("members").array as Array<*>)
                            .map { MemberId(it as UUID) }
                            .toSet()
                    PartyContext(
                        id = partyId,
                        owner = MemberId(row.uuid("owner_id")),
                        capacity = row.getInt("capacity"),
                        name = row.getString("name"),
                        expectedAt = row.getTimestamp("expected_at")?.toInstant(),
                        disbanded = row.getBoolean("disbanded"),
                        now = row.getTimestamp("now_ts").toInstant(),
                        started = row.getBoolean("started"),
                        members = members,
                    )
                },
                partyId.value,
            ).singleOrNull() ?: throw PartyMissing()

    private companion object {
        const val MAX_NICKNAME_LENGTH = 16
        const val LIST_TARGET = "party-invitations"
        const val LIST_SORT = "id:desc"
    }
}

private data class PartyMeta(
    val name: String,
    val started: Boolean,
)

private data class PartyContext(
    val id: PartyId,
    val owner: MemberId,
    val capacity: Int,
    val name: String,
    val expectedAt: Instant?,
    val disbanded: Boolean,
    val now: Instant,
    val started: Boolean,
    val members: Set<MemberId>,
) {
    val full: Boolean get() = members.size >= capacity
    val vacancies: Int get() = (capacity - members.size).coerceAtLeast(0)
    val expired: Boolean get() = expectedAt != null && expectedAt <= now
}

private data class InvitationRow(
    val id: UUID,
    val partyId: PartyId,
    val recipient: MemberId,
    val reply: Reply?,
    val expired: Boolean,
)

private fun resolveExpiresReason(
    party: Party,
    expired: Boolean,
    started: Boolean,
    recipient: MemberId,
    now: Instant,
): InvitationExpiresReason? =
    when {
        party.disbanded -> InvitationExpiresReason.DISBANDED
        expired -> InvitationExpiresReason.EXPIRED
        recipient in party.members -> InvitationExpiresReason.ALREADY_JOINED
        started -> InvitationExpiresReason.STARTED
        party.full -> InvitationExpiresReason.FULL
        party.expired(now) -> InvitationExpiresReason.EXPIRED
        else -> null
    }

private fun InvitationRow.toView(context: PartyContext): InvitationView {
    if (reply != null) {
        return InvitationView(
            id = id,
            party = partyId,
            sender = context.owner,
            recipient = recipient,
            status = reply.toInvitationStatus(),
            expiresReason = null,
            partyName = context.name,
            expectedAt = context.expectedAt,
            vacancies = context.vacancies,
        )
    }
    val reason =
        when {
            context.disbanded -> InvitationExpiresReason.DISBANDED
            expired -> InvitationExpiresReason.EXPIRED
            recipient in context.members -> InvitationExpiresReason.ALREADY_JOINED
            context.started -> InvitationExpiresReason.STARTED
            context.full -> InvitationExpiresReason.FULL
            context.expired -> InvitationExpiresReason.EXPIRED
            else -> null
        }
    return InvitationView(
        id = id,
        party = partyId,
        sender = context.owner,
        recipient = recipient,
        status = if (reason == null) InvitationStatus.PENDING else InvitationStatus.EXPIRED,
        expiresReason = reason,
        partyName = context.name,
        expectedAt = context.expectedAt,
        vacancies = context.vacancies,
    )
}

private fun Reply.toInvitationStatus(): InvitationStatus =
    when (this) {
        Reply.ACCEPTED -> InvitationStatus.ACCEPTED
        Reply.DECLINED -> InvitationStatus.DECLINED
    }

private fun InvitationExpiresReason.toFailure(): RuntimeException =
    when (this) {
        InvitationExpiresReason.ALREADY_JOINED -> AlreadyJoined()
        InvitationExpiresReason.FULL -> PartyFull()
        InvitationExpiresReason.EXPIRED -> InvitationExpired()
        InvitationExpiresReason.STARTED -> InvitationExpired()
        InvitationExpiresReason.DISBANDED -> InvitationExpired()
    }

private fun parseCursorUuid(raw: String): UUID =
    try {
        UUID.fromString(raw)
    } catch (_: IllegalArgumentException) {
        throw InvitationCursorInvalid()
    }
