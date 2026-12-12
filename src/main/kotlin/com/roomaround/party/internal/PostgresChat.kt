// 같은 파티의 참여자만 메시지를 쓰고 읽을 수 있도록 검사한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.Message
import com.roomaround.party.PartyChat
import com.roomaround.party.PartyId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
internal class PostgresChat(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
) : PartyChat {
    override fun send(
        id: PartyId,
        actor: MemberId,
        body: String,
    ) {
        require(body.isNotBlank())
        parties.lock(id).requireMember(actor)
        db.update("insert into party_message(party_id,author_id,body) values (?,?,?)", id.value, actor.value, body)
    }

    override fun messages(
        id: PartyId,
        actor: MemberId,
    ): List<Message> {
        parties.lock(id).requireMember(actor)
        return db.query(
            "select author_id,body from party_message where party_id=? order by id",
            { row, _ -> Message(MemberId(row.uuid("author_id")), row.getString("body")) },
            id.value,
        )
    }
}
