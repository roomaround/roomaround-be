// 파티 잠금과 토큰 해시를 사용해 초대 링크 발급, 게스트 미리보기 및 수락 확정을 처리한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.party.InviteLinkExpired
import com.roomaround.party.InviteLinkIssued
import com.roomaround.party.InviteLinkMissing
import com.roomaround.party.InviteLinkPreview
import com.roomaround.party.InviteLinks
import com.roomaround.party.InvitePreviewAvailability
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyFull
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Service
internal class PostgresInviteLinks(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val blocks: MemberBlocks,
    private val previewQuota: InviteLinkPreviewQuota,
    @Value("\${roomaround.invitation.link-base-url:https://example.org/join}")
    linkBaseUrl: String,
    @Value("\${roomaround.invitation.link-ttl-days:7}")
    linkTtlDays: Long,
) : InviteLinks {
    private val baseUrl = linkBaseUrl.trimEnd('/')
    private val defaultTtl = Duration.ofDays(linkTtlDays.coerceAtLeast(1))
    private val random = SecureRandom()

    @Transactional
    override fun issue(
        partyId: PartyId,
        actor: MemberId,
    ): InviteLinkIssued {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        party.requireActive()
        val now = parties.now()
        val meta = loadPartyMeta(partyId)
        if (meta.started || party.expired(now) || party.full) throw PartyConflict()

        val id = UUID.randomUUID()
        val rawToken = generateToken()
        val tokenHash = hashToken(rawToken)
        val defaultExpiry = now.plus(defaultTtl)
        val expiresAt =
            party.expectedAt?.let { if (it.isBefore(defaultExpiry)) it else defaultExpiry } ?: defaultExpiry

        db.update(
            """insert into party_invite_link(id, party_id, created_by, token_hash, expires_at)
               values (?, ?, ?, ?, ?)""",
            id,
            partyId.value,
            actor.value,
            tokenHash,
            Timestamp.from(expiresAt),
        )
        return InviteLinkIssued(
            id = id,
            url = "$baseUrl/$rawToken",
            expiresAt = expiresAt,
        )
    }

    @Transactional(readOnly = true)
    override fun preview(
        token: String,
        viewer: MemberId?,
        clientKey: String?,
    ): InviteLinkPreview {
        val quotaKey = viewer?.value?.toString() ?: clientKey ?: "anonymous"
        previewQuota.check(quotaKey)
        validateToken(token)
        val link = findLinkByHash(hashToken(token)) ?: throw InviteLinkMissing()
        val context = loadPartyContext(link.partyId)
        val availability =
            when {
                context.disbanded -> InvitePreviewAvailability.DISBANDED
                link.expiresAt <= context.now -> InvitePreviewAvailability.EXPIRED
                viewer != null && viewer in context.members -> InvitePreviewAvailability.ALREADY_JOINED
                context.started -> InvitePreviewAvailability.STARTED
                context.full -> InvitePreviewAvailability.FULL
                context.expired -> InvitePreviewAvailability.EXPIRED
                else -> InvitePreviewAvailability.OPEN
            }
        return InviteLinkPreview(
            name = context.name,
            expectedAt = context.expectedAt ?: link.expiresAt,
            vacancies = context.vacancies,
            availability = availability,
        )
    }

    @Transactional
    override fun accept(
        token: String,
        actor: MemberId,
    ): PartyId {
        validateToken(token)
        val link = findLinkByHash(hashToken(token)) ?: throw InviteLinkMissing()
        val party = parties.lock(link.partyId)
        if (actor in party.members) {
            return link.partyId
        }
        val now = parties.now()
        val meta = loadPartyMeta(link.partyId)
        val linkExpired = link.expiresAt <= now
        if (party.disbanded || linkExpired || meta.started) {
            throw InviteLinkExpired()
        }
        if (party.expired(now)) {
            throw InviteLinkExpired()
        }
        if (party.full) throw PartyFull()
        val activeActor =
            db.queryForObject(
                "select exists(select 1 from member_account where id = ? and auth_status = 'ACTIVE')",
                Boolean::class.java,
                actor.value,
            ) == true
        if (!activeActor) throw PartyConflict()
        if (blocks.isBlockedBetween(party.owner, actor)) throw PartyConflict()
        if (link.createdBy != party.owner && blocks.isBlockedBetween(link.createdBy, actor)) throw PartyConflict()

        db.update(
            """insert into participant(party_id, member_id, left_at) values (?, ?, null)
               on conflict (party_id, member_id) do update set left_at = null""",
            link.partyId.value,
            actor.value,
        )
        return link.partyId
    }

    private fun findLinkByHash(tokenHash: String): InviteLinkRow? =
        db
            .query(
                """select id, party_id, created_by, expires_at
                   from party_invite_link
                   where token_hash = ?""",
                { row, _ ->
                    InviteLinkRow(
                        id = row.uuid("id"),
                        partyId = PartyId(row.uuid("party_id")),
                        createdBy = MemberId(row.uuid("created_by")),
                        expiresAt = row.getTimestamp("expires_at").toInstant(),
                    )
                },
                tokenHash,
            ).singleOrNull()

    private fun loadPartyMeta(partyId: PartyId): InviteLinkPartyMeta =
        db
            .query(
                """select (exists(
                               select 1 from poll v
                               join recommendation r on r.id = v.round_id
                               where r.party_id = p.id and not r.invalidated
                           )
                           or exists(select 1 from selection where party_id = p.id)
                           or exists(select 1 from booking where party_id = p.id)) as started
                   from party p where p.id = ?""",
                { row, _ -> InviteLinkPartyMeta(row.getBoolean("started")) },
                partyId.value,
            ).singleOrNull() ?: throw PartyMissing()

    private fun loadPartyContext(partyId: PartyId): InviteLinkPartyContext =
        db
            .query(
                """select p.capacity,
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
                    InviteLinkPartyContext(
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

    private fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private companion object {
        const val TOKEN_BYTES = 32
        const val MAX_TOKEN_LENGTH = 512

        fun validateToken(token: String) {
            require(token.isNotBlank() && '\u0000' !in token && token.length <= MAX_TOKEN_LENGTH)
        }

        fun hashToken(token: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }
    }
}

private data class InviteLinkRow(
    val id: UUID,
    val partyId: PartyId,
    val createdBy: MemberId,
    val expiresAt: Instant,
)

private data class InviteLinkPartyMeta(
    val started: Boolean,
)

private data class InviteLinkPartyContext(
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
