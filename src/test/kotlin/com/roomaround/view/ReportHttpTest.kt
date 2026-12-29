// 신고 접수 HTTP 계약의 대상 검증, 중복 병합, 멱등 재시도와 운영자 통지 실패 격리를 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.community.OperatorReportAlert
import com.roomaround.community.OperatorReportNotifier
import com.roomaround.community.ReportNotificationOutcome
import com.roomaround.community.ReportTargetType
import com.roomaround.community.internal.ReportNotificationDispatcher
import com.roomaround.member.MemberTestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, ReportHttpTest.NotifierConfig::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class ReportHttpTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val sessions: MemberTestSessions,
    @Autowired private val db: JdbcTemplate,
    @Autowired private val mapper: ObjectMapper,
    @Autowired private val notifier: RecordingNotifier,
    @Autowired private val dispatcher: ReportNotificationDispatcher,
) {
    @Autowired
    private lateinit var transactions: TransactionTemplate

    private val path = "/api/v1/reports"

    @BeforeEach
    fun resetNotifier() {
        db.update("delete from report")
        notifier.reset()
    }

    @Test
    fun `토큰 없거나 유효하지 않으면 401로 거부한다`() {
        val body =
            """
            {"targetType":"POST","targetId":"${UUID.randomUUID()}","reason":"사유","requestId":"${UUID.randomUUID()}"}
            """.trimIndent()
        mvc
            .post(path) {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect {
                status { isUnauthorized() }
                header { string("WWW-Authenticate", "Bearer") }
                jsonPath("$.code") { value("AUTH_REQUIRED") }
            }
        mvc
            .post(path) {
                header("Authorization", "Bearer invalid-token")
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.code") { value("INVALID_TOKEN") }
            }
    }

    @Test
    fun `게시글 댓글 회원 파티 신고가 202로 접수되고 최소 영수증만 반환한다`() {
        val alice = member()
        val bob = member()
        val postId = post(bob)
        val commentId = comment(postId, bob)
        val partyId = party(alice)

        val targets =
            listOf(
                ReportTargetType.POST to postId.toString(),
                ReportTargetType.COMMENT to commentId.toString(),
                ReportTargetType.MEMBER to bob.toString(),
                ReportTargetType.PARTY to partyId.toString(),
            )
        for ((type, targetId) in targets) {
            val result =
                submit(alice, type.name, targetId, "신고 사유", UUID.randomUUID())
                    .andExpect {
                        status { isAccepted() }
                        jsonPath("$.status") { value("RECEIVED") }
                    }.andReturn()
            val node = mapper.readTree(result.response.contentAsString)
            assertEquals(setOf("id", "status"), node.propertyNames().toSet())
            val receiptId = UUID.fromString(node.get("id").asString())
            assertEquals("SENT", notificationStatus(receiptId))
        }
        assertEquals(4, notifier.alerts.size)
        assertTrue(notifier.alerts.all { it.targetType != ReportTargetType.MEMBER || it.targetId == bob.toString() })
    }

    @Test
    fun `같은 요청 키 재전송과 동일 대상 중복 신고는 기존 영수증으로 합치고 중복 통지를 막는다`() {
        val alice = member()
        val bob = member()
        val postId = post(bob)
        val requestId = UUID.randomUUID()

        val firstId = submitReceiptId(alice, "POST", postId.toString(), "스포일러입니다.", requestId)
        val replayId = submitReceiptId(alice, "POST", postId.toString(), "스포일러입니다.", requestId)
        val mergedId = submitReceiptId(alice, "POST", postId.toString(), "다른 사유로 재신고", UUID.randomUUID())

        assertEquals(firstId, replayId)
        assertEquals(firstId, mergedId)
        assertEquals(1, countReports(alice, "post_id", postId))
        assertEquals(1, notifier.alerts.size)
        assertEquals(1, notificationAttempts(firstId))

        // 같은 requestId에 다른 사유나 대상을 보내면 400 INVALID_REQUEST
        submit(alice, "POST", postId.toString(), "변경된 사유", requestId).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_REQUEST") }
        }
        submit(alice, "MEMBER", bob.toString(), "스포일러입니다.", requestId).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_REQUEST") }
        }
    }

    @Test
    fun `서로 다른 신고자의 동일 대상 신고는 서로의 영수증과 신고자 정보를 노출하지 않는다`() {
        val alice = member()
        val bob = member()
        val charlie = member()
        val postId = post(charlie)

        val aliceReceipt = submitReceiptId(alice, "POST", postId.toString(), "사유1", UUID.randomUUID())
        val bobReceipt = submitReceiptId(bob, "POST", postId.toString(), "사유2", UUID.randomUUID())

        assertNotEquals(aliceReceipt, bobReceipt)
        assertEquals(2, notifier.alerts.size)
        assertEquals(setOf(aliceReceipt, bobReceipt), notifier.alerts.map { it.reportId }.toSet())
    }

    @Test
    fun `운영자 통지 실패 시에도 신고는 202로 저장되고 재시도 성공 후 중복 통지하지 않는다`() {
        val alice = member()
        val bob = member()
        val postId = post(bob)
        notifier.nextBehavior.set { throw IllegalStateException("private-$alice-secret") }

        val receiptId = submitReceiptId(alice, "POST", postId.toString(), "민감 사유", UUID.randomUUID())
        assertEquals("FAILED", notificationStatus(receiptId))
        assertEquals(1, notificationAttempts(receiptId))

        // 재시도 시 성공으로 전환
        notifier.nextBehavior.set { ReportNotificationOutcome.SENT }
        assertEquals(1, dispatcher.retryPending())
        assertEquals("SENT", notificationStatus(receiptId))
        assertEquals(2, notificationAttempts(receiptId))
        assertNotNull(notifiedAt(receiptId))

        // 이미 SENT 상태인 건은 다시 재시도하지 않음
        assertEquals(0, dispatcher.retryPending())
        assertEquals(2, notificationAttempts(receiptId))
        assertEquals(1, notifier.alerts.size)
    }

    @Test
    fun `채널 미확정 기본 동작은 PENDING 상태를 유지한다`() {
        val alice = member()
        val bob = member()
        val postId = post(bob)
        notifier.nextBehavior.set { ReportNotificationOutcome.DEFERRED }

        val receiptId = submitReceiptId(alice, "POST", postId.toString(), "신고", UUID.randomUUID())
        assertEquals("PENDING", notificationStatus(receiptId))
        assertNull(notifiedAt(receiptId))
        assertEquals(1, notificationAttempts(receiptId))
    }

    @Test
    fun `접근 불가 대상은 404이고 본인 신고와 잘못된 입력은 400으로 거부한다`() {
        val alice = member()
        val bob = member()
        val charlie = member()
        val withdrawn = member(status = "WITHDRAWN")
        val deletedPost = post(bob, deleted = true)
        val blockedPost = post(charlie)
        val blockedPostComment = comment(blockedPost, bob)
        val activePost = post(bob)
        val deletedComment = comment(activePost, bob, deleted = true)
        val otherParty = party(charlie)

        db.update("insert into member_block(blocker_id, blocked_id) values (?,?)", alice, charlie)

        // 404 cases
        for ((type, targetId) in listOf(
            "POST" to UUID.randomUUID().toString(),
            "POST" to deletedPost.toString(),
            "POST" to blockedPost.toString(),
            "COMMENT" to "999999999",
            "COMMENT" to deletedComment.toString(),
            "COMMENT" to blockedPostComment.toString(),
            "MEMBER" to UUID.randomUUID().toString(),
            "MEMBER" to withdrawn.toString(),
            "PARTY" to UUID.randomUUID().toString(),
            "PARTY" to otherParty.toString(),
        )) {
            submit(alice, type, targetId, "사유", UUID.randomUUID()).andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        }

        // 400 cases
        for ((type, targetId, reason) in listOf(
            Triple("MEMBER", alice.toString(), "본인 신고"),
            Triple("COMMENT", "0", "사유"),
            Triple("COMMENT", "01", "사유"),
            Triple("COMMENT", "not-a-number", "사유"),
            Triple("POST", "1-2-3-4-5", "사유"),
            Triple("POST", activePost.toString(), "   "),
            Triple("POST", activePost.toString(), "a".repeat(501)),
        )) {
            submit(alice, type, targetId, reason, UUID.randomUUID()).andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_REQUEST") }
            }
        }
        assertFalse(notifier.alerts.isNotEmpty())
    }

    private fun submit(
        actor: UUID,
        targetType: String,
        targetId: String,
        reason: String,
        requestId: UUID,
    ) = mvc.post(path) {
        header("Authorization", "Bearer " + sessions.accessToken(actor))
        contentType = MediaType.APPLICATION_JSON
        content =
            mapper.writeValueAsString(
                mapOf(
                    "targetType" to targetType,
                    "targetId" to targetId,
                    "reason" to reason,
                    "requestId" to requestId.toString(),
                ),
            )
    }

    private fun submitReceiptId(
        actor: UUID,
        targetType: String,
        targetId: String,
        reason: String,
        requestId: UUID,
    ): UUID {
        val result =
            submit(actor, targetType, targetId, reason, requestId)
                .andExpect {
                    status { isAccepted() }
                    jsonPath("$.status") { value("RECEIVED") }
                }.andReturn()
        val node = mapper.readTree(result.response.contentAsString)
        return UUID.fromString(node.get("id").asString())
    }

    private fun member(status: String = "ACTIVE"): UUID {
        val id = UUID.randomUUID()
        val nickname = "R" + id.toString().substringBefore('-')
        db.update(
            "insert into member_account(id,nickname,email,auth_status) values (?,?,?,?)",
            id,
            nickname,
            "report-$nickname@example.org",
            status,
        )
        return id
    }

    private fun post(
        author: UUID,
        deleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        db.update(
            """
            insert into post(id, author_id, request_id, title, body, deleted_at)
            values (?,?,?,?,?, case when ? then clock_timestamp() else null end)
            """.trimIndent(),
            id,
            author,
            UUID.randomUUID(),
            "제목",
            "본문",
            deleted,
        )
        return id
    }

    private fun comment(
        postId: UUID,
        author: UUID,
        deleted: Boolean = false,
    ): Long =
        db.queryForObject(
            """
            insert into post_comment(author_id, post_id, body, deleted_at)
            values (?,?,?, case when ? then clock_timestamp() else null end)
            returning id
            """.trimIndent(),
            Long::class.java,
            author,
            postId,
            "댓글",
            deleted,
        )!!

    private fun party(owner: UUID): UUID {
        val id = UUID.randomUUID()
        transactions.executeWithoutResult {
            db.update(
                "insert into party(id, owner_id, capacity, name, intro) values (?,?,4,'파티','소개')",
                id,
                owner,
            )
            db.update(
                "insert into participant(party_id, member_id) values (?,?)",
                id,
                owner,
            )
        }
        return id
    }

    private fun countReports(
        reporter: UUID,
        targetColumn: String,
        targetId: Any,
    ): Int =
        db.queryForObject(
            "select count(*) from report where reporter_id = ? and $targetColumn = ?",
            Int::class.java,
            reporter,
            targetId,
        )!!

    private fun notificationStatus(receiptId: UUID): String =
        db.queryForObject(
            "select notification_status from report where receipt_id = ?",
            String::class.java,
            receiptId,
        )!!

    private fun notificationAttempts(receiptId: UUID): Int =
        db.queryForObject(
            "select notification_attempts from report where receipt_id = ?",
            Int::class.java,
            receiptId,
        )!!

    private fun notifiedAt(receiptId: UUID): Any? =
        db.queryForObject(
            "select notified_at from report where receipt_id = ?",
            Any::class.java,
            receiptId,
        )

    @TestConfiguration(proxyBeanMethods = false)
    class NotifierConfig {
        @Bean
        @Primary
        fun recordingNotifier(): RecordingNotifier = RecordingNotifier()
    }

    class RecordingNotifier : OperatorReportNotifier {
        val alerts = CopyOnWriteArrayList<OperatorReportAlert>()
        val nextBehavior =
            AtomicReference<(OperatorReportAlert) -> ReportNotificationOutcome> {
                ReportNotificationOutcome.SENT
            }

        fun reset() {
            alerts.clear()
            nextBehavior.set { ReportNotificationOutcome.SENT }
        }

        override fun notify(alert: OperatorReportAlert): ReportNotificationOutcome {
            val outcome = nextBehavior.get()(alert)
            alerts += alert
            return outcome
        }
    }
}
