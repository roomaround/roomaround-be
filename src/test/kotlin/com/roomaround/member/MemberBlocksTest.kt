// 회원 차단 도메인의 멱등 저장, 동일 시각 커서 정렬, 비활성 대상 처리와 양방향 조회를 검증한다.
package com.roomaround.member

import com.roomaround.TestcontainersConfiguration
import com.roomaround.api.ApiFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class)
@SpringBootTest
internal class MemberBlocksTest(
    @Autowired private val blocks: MemberBlocks,
    @Autowired private val db: JdbcTemplate,
) {
    private fun member(
        status: String = "ACTIVE",
        avatar: String? = null,
    ): MemberId {
        val id = UUID.randomUUID()
        val nickname = "B" + id.toString().substringBefore('-')
        db.update(
            "insert into member_account(id,nickname,avatar,email,auth_status) values (?,?,?,?,?)",
            id,
            nickname,
            avatar,
            "member-$nickname@example.org",
            status,
        )
        return MemberId(id)
    }

    @Test
    fun `본인 차단과 비활성 또는 없는 회원 차단을 거부하고 중복 차단과 해제는 멱등 처리한다`() {
        val actor = member()
        val target = member(avatar = "https://example.org/avatar.png")

        assertThrows<SelfBlockNotAllowed> { blocks.block(actor, actor) }
        assertThrows<BlockedMemberMissing> { blocks.block(actor, MemberId(UUID.randomUUID())) }
        listOf("PENDING", "BLOCKED", "WITHDRAWN").forEach { status ->
            assertThrows<BlockedMemberMissing> { blocks.block(actor, member(status = status)) }
        }

        blocks.block(actor, target)
        val firstBlockedAt =
            db.queryForObject(
                "select blocked_at from member_block where blocker_id = ? and blocked_id = ?",
                OffsetDateTime::class.java,
                actor.value,
                target.value,
            )
        blocks.block(actor, target)
        val secondBlockedAt =
            db.queryForObject(
                "select blocked_at from member_block where blocker_id = ? and blocked_id = ?",
                OffsetDateTime::class.java,
                actor.value,
                target.value,
            )
        assertEquals(firstBlockedAt, secondBlockedAt)

        blocks.unblock(actor, target)
        blocks.unblock(actor, target)
        blocks.unblock(actor, MemberId(UUID.randomUUID()))
        blocks.unblock(actor, actor)
        assertFalse(blocks.isBlockedBetween(actor, target))
    }

    @Test
    fun `동시 중복 차단 요청도 한 건만 저장되고 모두 성공한다`() {
        val actor = member()
        val target = member()
        val barrier = CyclicBarrier(2)

        Executors.newFixedThreadPool(2).use { pool ->
            val tasks =
                List(2) {
                    pool.submit {
                        barrier.await(10, TimeUnit.SECONDS)
                        blocks.block(actor, target)
                    }
                }
            tasks.forEach { it.get(15, TimeUnit.SECONDS) }
        }

        val count =
            db.queryForObject(
                "select count(*) from member_block where blocker_id = ? and blocked_id = ?",
                Int::class.java,
                actor.value,
                target.value,
            )
        assertEquals(1, count)
    }

    @Test
    fun `동일 시각에 차단한 항목도 blocked_id 내림차순으로 누락 없이 페이지네이션하고 탈퇴 회원은 제외한다`() {
        val actor = member()
        val t1 = member()
        val t2 = member()
        val t3 = member()
        val withdrawn = member()
        val older = member()

        val sameTime = OffsetDateTime.ofInstant(Instant.parse("2026-12-20T12:00:00.123456Z"), ZoneOffset.UTC)
        val olderTime = OffsetDateTime.ofInstant(Instant.parse("2026-12-19T12:00:00Z"), ZoneOffset.UTC)
        listOf(t1, t2, t3, withdrawn).forEach { target ->
            db.update(
                "insert into member_block(blocker_id,blocked_id,blocked_at) values (?,?,?)",
                actor.value,
                target.value,
                sameTime,
            )
        }
        db.update(
            "insert into member_block(blocker_id,blocked_id,blocked_at) values (?,?,?)",
            actor.value,
            older.value,
            olderTime,
        )
        db.update("update member_account set auth_status='WITHDRAWN' where id=?", withdrawn.value)

        val expectedOrder =
            listOf(t1, t2, t3)
                .map { it.value }
                .sortedByDescending { it.toString() } + older.value

        val firstPage = blocks.blockedMembers(actor, cursor = null, limit = 2)
        assertEquals(expectedOrder.take(2), firstPage.items.map { it.id })
        assertNotNull(firstPage.nextCursor)

        val secondPage = blocks.blockedMembers(actor, cursor = firstPage.nextCursor, limit = 2)
        assertEquals(expectedOrder.drop(2), secondPage.items.map { it.id })
        assertNull(secondPage.nextCursor)

        // 탈퇴한 대상의 기존 차단 행도 해제 요청으로 정리할 수 있다.
        blocks.unblock(actor, withdrawn)
        val remainingWithdrawn =
            db.queryForObject(
                "select count(*) from member_block where blocker_id = ? and blocked_id = ?",
                Int::class.java,
                actor.value,
                withdrawn.value,
            )
        assertEquals(0, remainingWithdrawn)
    }

    @Test
    fun `양방향 차단 조회는 방향과 무관하게 관계를 반환하고 타인의 커서는 거부한다`() {
        val alice = member()
        val bob = member()
        val carol = member()
        val dave = member()

        blocks.block(alice, bob)
        blocks.block(carol, alice)

        assertFalse(blocks.isBlockedBetween(alice, alice))
        assertTrue(blocks.isBlockedBetween(alice, bob))
        assertTrue(blocks.isBlockedBetween(bob, alice))
        assertTrue(blocks.isBlockedBetween(alice, carol))
        assertTrue(blocks.isBlockedBetween(carol, alice))
        assertFalse(blocks.isBlockedBetween(alice, dave))

        assertEquals(setOf(bob, carol), blocks.blockedRelations(alice))
        assertEquals(setOf(alice), blocks.blockedRelations(bob))
        assertEquals(setOf(bob), blocks.blockedRelationsAmong(alice, setOf(alice, bob, dave)))
        assertEquals(emptySet<MemberId>(), blocks.blockedRelationsAmong(alice, emptySet()))

        // 양쪽 모두 차단했을 때 한쪽만 해제해도 양방향 관계는 유지된다.
        blocks.block(bob, alice)
        blocks.unblock(alice, bob)
        assertTrue(blocks.isBlockedBetween(alice, bob))
        blocks.unblock(bob, alice)
        assertFalse(blocks.isBlockedBetween(alice, bob))

        blocks.block(alice, bob)
        blocks.block(alice, dave)
        val cursor = checkNotNull(blocks.blockedMembers(alice, limit = 1).nextCursor)
        val failure = assertThrows<ApiFailure> { blocks.blockedMembers(bob, cursor = cursor, limit = 1) }
        assertEquals(400, failure.status)
        assertEquals("INVALID_CURSOR", failure.code)
    }
}
