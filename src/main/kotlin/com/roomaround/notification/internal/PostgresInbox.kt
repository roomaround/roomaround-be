// 파티 이벤트를 같은 트랜잭션에서 수신자별 알림으로 저장한다.
package com.roomaround.notification.internal

import com.roomaround.member.MemberId
import com.roomaround.notification.Inbox
import com.roomaround.notification.Notice
import com.roomaround.party.Invitation
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.util.UUID

@Service
internal class PostgresInbox(
    private val db: JdbcTemplate,
) : Inbox {
    @EventListener
    fun notify(invitation: Invitation) {
        val target = if (invitation.reply == null) invitation.recipient else invitation.sender
        db.update(
            """insert into notification(recipient_id,invitation_id,kind) values (?,?,?)
               on conflict do nothing""",
            target.value,
            invitation.id,
            invitation.reply?.name ?: "INVITED",
        )
    }

    override fun list(actor: MemberId): List<Notice> =
        db.query(
            "select invitation_id,kind,read_at from notification where recipient_id=?",
            { row, _ ->
                Notice(
                    row.getObject("invitation_id", UUID::class.java),
                    row.getString("kind"),
                    row.getTimestamp("read_at")?.toInstant(),
                )
            },
            actor.value,
        )

    override fun read(
        actor: MemberId,
        invitationId: UUID,
    ) {
        db.update(
            """update notification set read_at=clock_timestamp()
               where recipient_id=? and invitation_id=? and read_at is null""",
            actor.value,
            invitationId,
        )
    }
}
