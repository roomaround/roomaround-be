// 파티 이벤트를 같은 트랜잭션에서 수신자별 알림으로 저장한다.
package com.roomaround.notification.internal

import com.roomaround.member.MemberId
import com.roomaround.notification.Inbox
import com.roomaround.notification.Notice
import com.roomaround.notification.NotificationCursorKey
import com.roomaround.notification.NotificationEntry
import com.roomaround.party.Invitation
import com.roomaround.party.Invitations
import com.roomaround.party.PartyId
import com.roomaround.party.VoteStarted
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.sql.Timestamp
import java.util.UUID

@Service
internal class PostgresInbox(
    private val db: JdbcTemplate,
    private val invitations: Invitations,
) : Inbox {
    @EventListener
    fun notify(invitation: Invitation) {
        val target = if (invitation.reply == null) invitation.recipient else invitation.sender
        db.update(
            """insert into notification(recipient_id,invitation_id,kind,party_id) values (?,?,?,?)
               on conflict do nothing""",
            target.value,
            invitation.id,
            invitation.reply?.name ?: "INVITED",
            invitation.party.value,
        )
    }

    @EventListener
    fun notify(event: VoteStarted) {
        db.update(
            """insert into notification(recipient_id,round_id,kind,party_id)
               select unnest(?::uuid[]),?,'VOTE_STARTED',? on conflict do nothing""",
            event.members.map { it.value }.toTypedArray(),
            event.roundId,
            event.party.value,
        )
    }

    override fun list(actor: MemberId): List<Notice> {
        val rows =
            db.query(
                """select * from notification
                   where recipient_id=? order by created_at desc,coalesce(invitation_id,round_id)""",
                { row, _ ->
                    val notice =
                        Notice(
                            null,
                            row.getObject("round_id", UUID::class.java),
                            PartyId(row.getObject("party_id", UUID::class.java)),
                            row.getTimestamp("created_at").toInstant(),
                            row.getString("kind"),
                            row.getTimestamp("read_at")?.toInstant(),
                        )
                    row.getObject("invitation_id", UUID::class.java) to notice
                },
                actor.value,
            )
        val ids = rows.mapNotNull { it.first }.toSet()
        val current = if (ids.isEmpty()) emptyMap() else invitations.findForMember(actor, ids)
        return rows.map { (id, notice) -> notice.copy(invitation = id?.let(current::getValue)) }
    }

    override fun listPage(
        actor: MemberId,
        unreadOnly: Boolean,
        after: NotificationCursorKey?,
        limit: Int,
    ): List<NotificationEntry> {
        val unreadFilter = if (unreadOnly) " and read_at is null" else ""
        val cursorFilter =
            if (after != null) {
                " and (created_at < ? or (created_at = ? and coalesce(invitation_id, round_id) < ?))"
            } else {
                ""
            }
        val sql =
            """select coalesce(invitation_id, round_id) as id, kind, party_id,
                      invitation_id, round_id, created_at, read_at
               from notification
               where recipient_id = ?$unreadFilter$cursorFilter
               order by created_at desc, coalesce(invitation_id, round_id) desc
               limit ?"""
        val mapper =
            org.springframework.jdbc.core.RowMapper { row, _ ->
                NotificationEntry(
                    id = row.getObject("id", UUID::class.java),
                    kind = row.getString("kind"),
                    partyId = row.getObject("party_id", UUID::class.java),
                    invitationId = row.getObject("invitation_id", UUID::class.java),
                    roundId = row.getObject("round_id", UUID::class.java),
                    createdAt = row.getTimestamp("created_at").toInstant(),
                    readAt = row.getTimestamp("read_at")?.toInstant(),
                )
            }
        return if (after == null) {
            db.query(sql, mapper, actor.value, limit)
        } else {
            val timestamp = Timestamp.from(after.createdAt)
            db.query(sql, mapper, actor.value, timestamp, timestamp, after.id, limit)
        }
    }

    override fun unreadCount(actor: MemberId): Long =
        db.queryForObject(
            "select count(*) from notification where recipient_id = ? and read_at is null",
            Long::class.java,
            actor.value,
        ) ?: 0L

    override fun read(
        actor: MemberId,
        sourceId: UUID,
    ) {
        db.update(
            """update notification set read_at=clock_timestamp()
               where recipient_id=? and coalesce(invitation_id,round_id)=? and read_at is null""",
            actor.value,
            sourceId,
        )
    }

    override fun markRead(
        actor: MemberId,
        notificationId: UUID,
    ): Boolean {
        val updated =
            db.update(
                """update notification set read_at=clock_timestamp()
                   where recipient_id=? and coalesce(invitation_id,round_id)=? and read_at is null""",
                actor.value,
                notificationId,
            )
        if (updated > 0) return true
        return db.queryForObject(
            """select exists(select 1 from notification
               where recipient_id=? and coalesce(invitation_id,round_id)=?)""",
            Boolean::class.java,
            actor.value,
            notificationId,
        ) == true
    }

    override fun readAll(actor: MemberId) {
        db.update(
            "update notification set read_at=clock_timestamp() where recipient_id=? and read_at is null",
            actor.value,
        )
    }

    override fun deleteAllForRecipient(member: MemberId) {
        db.update("delete from notification where recipient_id=?", member.value)
    }
}
