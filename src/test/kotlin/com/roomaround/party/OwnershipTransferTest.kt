// 방장 위임의 도메인 상태 전이, DB 제약과 수락·철회 동시 경합을 검증한다.
package com.roomaround.party

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class)
@SpringBootTest
class OwnershipTransferTest {
    @Autowired private lateinit var members: Members

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var transfers: OwnershipTransfers

    @Autowired private lateinit var management: PartyManagement

    @Autowired private lateinit var db: JdbcTemplate

    private val filters = PartyFilters(8, setOf("SEOUL-MAPO"))
    private val conditions =
        PartyConditions(
            "위임 모임",
            "소개",
            3,
            Instant.parse("2100-01-01T00:00:00Z"),
            PartyCriteria(listOf("SEOUL-MAPO"), listOf("추리"), emptyList()),
        )

    private fun member(): MemberId {
        val id = MemberId(UUID.randomUUID())
        members.register(Identity("test", id.value.toString()), Member(id, "M" + id.value.toString().take(14)))
        return id
    }

    private fun partyWith(
        owner: MemberId,
        guests: List<MemberId>,
    ): PartyId {
        val partyId = parties.create(owner, guests.size + 1, Instant.parse("2100-01-01T00:00:00Z"))
        guests.forEach { guest ->
            invitations.answer(guest, invitations.invite(partyId, owner, guest).id, Reply.ACCEPTED)
        }
        return partyId
    }

    private fun ownerOf(partyId: PartyId): MemberId {
        val id = db.queryForObject("select owner_id from party where id=?", UUID::class.java, partyId.value)
        return MemberId(checkNotNull(id))
    }

    private fun statusOf(transferId: UUID): OwnershipTransferStatus {
        val status =
            db.queryForObject(
                "select status from ownership_transfer where id=?",
                String::class.java,
                transferId,
            )
        return OwnershipTransferStatus.valueOf(checkNotNull(status))
    }

    @Test
    fun `위임 도메인 모델은 당사자 가시성과 단일 상태 전이 규칙을 지킨다`() {
        val from = MemberId(UUID.randomUUID())
        val to = MemberId(UUID.randomUUID())
        val third = MemberId(UUID.randomUUID())
        val partyId = PartyId(UUID.randomUUID())
        assertThrows<IllegalArgumentException> {
            OwnershipTransfer(UUID.randomUUID(), partyId, from, from, OwnershipTransferStatus.PENDING)
        }
        val pending = OwnershipTransfer(UUID.randomUUID(), partyId, from, to, OwnershipTransferStatus.PENDING)
        assertTrue(pending.visibleTo(from))
        assertTrue(pending.visibleTo(to))
        assertFalse(pending.visibleTo(third))
        assertThrows<TransferRecipientRequired> { pending.answeredBy(from, Reply.ACCEPTED) }
        assertThrows<TransferRecipientRequired> { pending.answeredBy(third, Reply.DECLINED) }
        val accepted = pending.answeredBy(to, Reply.ACCEPTED)
        assertEquals(OwnershipTransferStatus.ACCEPTED, accepted.status)
        assertThrows<PartyConflict> { accepted.answeredBy(to, Reply.ACCEPTED) }
        assertThrows<PartyConflict> { accepted.answeredBy(to, Reply.DECLINED) }
        assertThrows<PartyConflict> { accepted.cancelledBy(from) }
        val declined = pending.answeredBy(to, Reply.DECLINED)
        assertEquals(OwnershipTransferStatus.DECLINED, declined.status)
        assertThrows<PartyConflict> { declined.cancelledBy(from) }
        val cancelled = pending.cancelledBy(from)
        assertEquals(OwnershipTransferStatus.CANCELLED, cancelled.status)
        assertThrows<PartyConflict> { cancelled.answeredBy(to, Reply.ACCEPTED) }
        assertThrows<PartyConflict> { pending.cancelledBy(to) }
    }

    @Test
    fun `수락과 철회가 동시에 들어와도 최종 방장은 한 명이고 상태가 일치한다`() {
        repeat(6) {
            val owner = member()
            val recipient = member()
            val partyId = partyWith(owner, listOf(recipient))
            val transfer = transfers.request(partyId, owner, recipient)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val barrier = CyclicBarrier(2)
                val acceptFuture =
                    pool.submit<Result<OwnershipTransfer>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        runCatching { transfers.answer(partyId, recipient, transfer.id, Reply.ACCEPTED) }
                    }
                val cancelFuture =
                    pool.submit<Result<Unit>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        runCatching { transfers.cancel(partyId, owner, transfer.id) }
                    }
                val accepted = acceptFuture.get(10, TimeUnit.SECONDS)
                val cancelled = cancelFuture.get(10, TimeUnit.SECONDS)
                assertTrue(accepted.isSuccess xor cancelled.isSuccess)
                if (accepted.isSuccess) {
                    assertEquals(OwnershipTransferStatus.ACCEPTED, statusOf(transfer.id))
                    assertEquals(recipient, ownerOf(partyId))
                    assertTrue(cancelled.exceptionOrNull() is OwnerRequired)
                    assertThrows<OwnerRequired> { management.edit(partyId, owner, conditions, filters, null) }
                    management.edit(partyId, recipient, conditions, filters, null)
                } else {
                    assertEquals(OwnershipTransferStatus.CANCELLED, statusOf(transfer.id))
                    assertEquals(owner, ownerOf(partyId))
                    assertTrue(accepted.exceptionOrNull() is PartyConflict)
                    management.edit(partyId, owner, conditions, filters, null)
                }
                assertThrows<PartyMissing> { transfers.current(partyId, owner) }
                assertThrows<PartyMissing> { transfers.current(partyId, recipient) }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `동시 위임 요청과 DB 제약은 파티당 대기 요청을 하나로 제한한다`() {
        val owner = member()
        val first = member()
        val second = member()
        val partyId = partyWith(owner, listOf(first, second))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val barrier = CyclicBarrier(2)
            val futures =
                listOf(first, second).map { target ->
                    pool.submit<Result<OwnershipTransfer>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        runCatching { transfers.request(partyId, owner, target) }
                    }
                }
            val results = futures.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it.isSuccess })
            assertTrue(results.single { it.isFailure }.exceptionOrNull() is PartyConflict)
        } finally {
            pool.shutdownNow()
        }
        assertThrows<DataIntegrityViolationException> {
            db.update(
                """insert into ownership_transfer(id,party_id,from_member_id,to_member_id,status)
                   values (?,?,?,?,'PENDING')""",
                UUID.randomUUID(),
                partyId.value,
                owner.value,
                second.value,
            )
        }
    }
}
