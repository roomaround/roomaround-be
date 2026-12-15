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

    @Transactional(readOnly = true)
    override fun messages(
        id: PartyId,
        actor: MemberId,
        before: Long,
        limit: Int,
    ): List<Message> {
        require(limit in 1..MAX_PAGE_SIZE)
        require(
            db.queryForObject(
                "select exists(select 1 from participant where party_id=? and member_id=?)",
                Boolean::class.java,
                id.value,
                actor.value,
            ) == true,
        )
        return db.query(
            "select id,author_id,body from party_message where party_id=? and id<? order by id desc limit ?",
            { row, _ -> Message(row.getLong("id"), MemberId(row.uuid("author_id")), row.getString("body")) },
            id.value,
            before,
            limit,
        )
    }

    private companion object {
        const val MAX_PAGE_SIZE = 100
    }
}
