// 알림 HTTP 계층의 페이지네이션, 커서 검증, 배지 일치, 멱등 읽음과 오류 응답을 단위 검증한다.
package com.roomaround.notification.internal

import com.roomaround.api.CursorPages
import com.roomaround.api.internal.ApiErrors
import com.roomaround.member.MemberId
import com.roomaround.notification.Inbox
import com.roomaround.notification.Notice
import com.roomaround.notification.NotificationCursorKey
import com.roomaround.notification.NotificationEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.Base64
import java.util.UUID

internal class NotificationHttpUnitTest {
    private val mapper = ObjectMapper()
    private val signingKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val pages = CursorPages(mapper, signingKey)
    private val inbox = FakeInbox()
    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(NotificationHttpApi(inbox, pages))
            .setControllerAdvice(ApiErrors())
            .setCustomArgumentResolvers(TestPrincipalResolver())
            .build()

    private val me = MemberId(UUID.fromString("00000000-0000-4000-8000-000000000001"))
    private val other = MemberId(UUID.fromString("00000000-0000-4000-8000-000000000002"))
    private val partyId = UUID.fromString("00000000-0000-4000-8000-000000000005")

    @Test
    fun `인증 정보가 없으면 모든 경로가 401 AUTH_REQUIRED를 반환한다`() {
        val sampleId = UUID.randomUUID()
        mvc.get("/api/v1/notifications").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc.get("/api/v1/notifications/unread-count").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc.put("/api/v1/notifications/$sampleId/read").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc.put("/api/v1/notifications/read-all").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
    }

    @Test
    fun `목록은 최신순과 동일 시각 ID 내림차순으로 정렬하고 커서 페이지네이션을 수행한다`() {
        val sameTime = Instant.parse("2027-01-03T09:00:00Z")
        val olderTime = Instant.parse("2027-01-02T09:00:00Z")
        val highId = UUID.fromString("00000000-0000-4000-8000-000000000020")
        val lowId = UUID.fromString("00000000-0000-4000-8000-000000000010")
        val oldId = UUID.fromString("00000000-0000-4000-8000-000000000030")
        val otherId = UUID.fromString("00000000-0000-4000-8000-000000000040")

        inbox.add(me, inviteEntry(lowId, "INVITED", sameTime))
        inbox.add(me, voteEntry(highId, sameTime))
        inbox.add(me, inviteEntry(oldId, "ACCEPTED", olderTime, olderTime.plusSeconds(10)))
        inbox.add(other, inviteEntry(otherId, "INVITED", sameTime.plusSeconds(10)))

        val firstRes =
            mvc
                .get("/api/v1/notifications") {
                    header(MEMBER_HEADER, me.value.toString())
                    param("limit", "2")
                }.andExpect {
                    status { isOk() }
                    content { contentTypeCompatibleWith(MediaType.APPLICATION_JSON) }
                    jsonPath("$.items.length()") { value(2) }
                    jsonPath("$.items[0].id") { value(highId.toString()) }
                    jsonPath("$.items[0].kind") { value("VOTE_STARTED") }
                    jsonPath("$.items[1].id") { value(lowId.toString()) }
                    jsonPath("$.items[1].kind") { value("INVITED") }
                    jsonPath("$.nextCursor") { isString() }
                }.andReturn()
                .response

        val cursor = mapper.readTree(firstRes.contentAsByteArray)["nextCursor"].asString()
        mvc
            .get("/api/v1/notifications") {
                header(MEMBER_HEADER, me.value.toString())
                param("cursor", cursor)
                param("limit", "2")
            }.andExpect {
                status { isOk() }
                jsonPath("$.items.length()") { value(1) }
                jsonPath("$.items[0].id") { value(oldId.toString()) }
                jsonPath("$.nextCursor") { value(null) }
            }
        assertCursorScopeRejected(cursor)
    }

    @Test
    fun `잘못된 커서, limit, unreadOnly, UUID 및 중복 파라미터는 400을 반환한다`() {
        assertBadRequest("/api/v1/notifications", "INVALID_CURSOR", mapOf("cursor" to listOf("tampered.cursor")))
        assertBadRequest("/api/v1/notifications", "INVALID_REQUEST", mapOf("cursor" to listOf("")))
        assertBadRequest("/api/v1/notifications", "INVALID_REQUEST", mapOf("limit" to listOf("0")))
        assertBadRequest("/api/v1/notifications", "INVALID_REQUEST", mapOf("limit" to listOf("51")))
        assertBadRequest("/api/v1/notifications", "INVALID_REQUEST", mapOf("limit" to listOf("abc")))
        assertBadRequest("/api/v1/notifications", "INVALID_REQUEST", mapOf("limit" to listOf("1", "2")))
        assertBadRequest("/api/v1/notifications", "INVALID_REQUEST", mapOf("unreadOnly" to listOf("yes")))
        mvc
            .put("/api/v1/notifications/not-a-uuid/read") {
                header(MEMBER_HEADER, me.value.toString())
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_REQUEST") }
            }
    }

    @Test
    fun `단건 읽음은 본인 알림에만 적용되고 최초 읽음 시각을 유지한다`() {
        val base = Instant.parse("2027-01-03T09:00:00Z")
        val firstId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        inbox.add(me, inviteEntry(firstId, "INVITED", base.plusSeconds(2)))
        inbox.add(other, inviteEntry(otherId, "INVITED", base.plusSeconds(3)))

        mvc
            .put("/api/v1/notifications/${UUID.randomUUID()}/read") {
                header(MEMBER_HEADER, me.value.toString())
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        mvc
            .put("/api/v1/notifications/$otherId/read") {
                header(MEMBER_HEADER, me.value.toString())
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        assertNull(inbox.find(other, otherId)?.readAt)

        inbox.now = Instant.parse("2027-01-03T10:00:00Z")
        mvc
            .put("/api/v1/notifications/$firstId/read") {
                header(MEMBER_HEADER, me.value.toString())
            }.andExpect { status { isNoContent() } }
        val firstReadAt = inbox.find(me, firstId)?.readAt
        assertNotNull(firstReadAt)

        inbox.now = Instant.parse("2027-01-03T11:00:00Z")
        mvc
            .put("/api/v1/notifications/$firstId/read") {
                header(MEMBER_HEADER, me.value.toString())
            }.andExpect { status { isNoContent() } }
        assertEquals(firstReadAt, inbox.find(me, firstId)?.readAt)
    }

    @Test
    fun `미확인 수는 unreadOnly 목록과 일치하고 전체 읽음은 타인 및 기존 시각을 보존한다`() {
        val base = Instant.parse("2027-01-03T09:00:00Z")
        val firstId = UUID.randomUUID()
        val secondId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val existingReadAt = Instant.parse("2027-01-03T10:00:00Z")
        inbox.add(me, inviteEntry(firstId, "INVITED", base.plusSeconds(2), existingReadAt))
        inbox.add(me, voteEntry(secondId, base.plusSeconds(1)))
        inbox.add(other, inviteEntry(otherId, "INVITED", base.plusSeconds(3)))

        assertUnreadCount(me, 1)
        mvc
            .get("/api/v1/notifications") {
                header(MEMBER_HEADER, me.value.toString())
                param("unreadOnly", "true")
            }.andExpect {
                status { isOk() }
                jsonPath("$.items.length()") { value(1) }
                jsonPath("$.items[0].id") { value(secondId.toString()) }
            }

        val allReadTime = Instant.parse("2027-01-03T12:00:00Z")
        inbox.now = allReadTime
        mvc
            .put("/api/v1/notifications/read-all") {
                header(MEMBER_HEADER, me.value.toString())
            }.andExpect { status { isNoContent() } }

        assertEquals(existingReadAt, inbox.find(me, firstId)?.readAt)
        assertEquals(allReadTime, inbox.find(me, secondId)?.readAt)
        assertNull(inbox.find(other, otherId)?.readAt)
        assertUnreadCount(me, 0)
        assertTrue(inbox.listPage(me, unreadOnly = true, after = null, limit = 20).isEmpty())
    }

    private fun assertCursorScopeRejected(cursor: String) {
        mvc
            .get("/api/v1/notifications") {
                header(MEMBER_HEADER, me.value.toString())
                param("unreadOnly", "true")
                param("cursor", cursor)
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_CURSOR") }
            }
        mvc
            .get("/api/v1/notifications") {
                header(MEMBER_HEADER, other.value.toString())
                param("cursor", cursor)
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_CURSOR") }
            }
    }

    private fun assertBadRequest(
        path: String,
        expectedCode: String,
        params: Map<String, List<String>>,
    ) {
        mvc
            .get(path) {
                header(MEMBER_HEADER, me.value.toString())
                params.forEach { (name, values) -> values.forEach { param(name, it) } }
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value(expectedCode) }
            }
    }

    private fun assertUnreadCount(
        actor: MemberId,
        expected: Int,
    ) {
        mvc
            .get("/api/v1/notifications/unread-count") {
                header(MEMBER_HEADER, actor.value.toString())
            }.andExpect {
                status { isOk() }
                jsonPath("$.count") { value(expected) }
            }
    }

    private fun inviteEntry(
        id: UUID,
        kind: String,
        createdAt: Instant,
        readAt: Instant? = null,
    ) = NotificationEntry(id, kind, partyId, invitationId = id, roundId = null, createdAt, readAt)

    private fun voteEntry(
        id: UUID,
        createdAt: Instant,
        readAt: Instant? = null,
    ) = NotificationEntry(id, "VOTE_STARTED", partyId, invitationId = null, roundId = id, createdAt, readAt)

    private class FakeInbox : Inbox {
        private val items = mutableMapOf<MemberId, MutableList<NotificationEntry>>()
        var now: Instant = Instant.parse("2027-01-03T10:00:00Z")

        fun add(
            owner: MemberId,
            entry: NotificationEntry,
        ) {
            items.getOrPut(owner) { mutableListOf() }.add(entry)
        }

        fun find(
            owner: MemberId,
            id: UUID,
        ): NotificationEntry? = items[owner]?.firstOrNull { it.id == id }

        override fun list(actor: MemberId): List<Notice> = emptyList()

        override fun listPage(
            actor: MemberId,
            unreadOnly: Boolean,
            after: NotificationCursorKey?,
            limit: Int,
        ): List<NotificationEntry> =
            items[actor]
                .orEmpty()
                .asSequence()
                .filter { !unreadOnly || it.readAt == null }
                .sortedWith(compareByDescending<NotificationEntry> { it.createdAt }.thenByDescending { it.id })
                .filter { row ->
                    after == null ||
                        row.createdAt < after.createdAt ||
                        (row.createdAt == after.createdAt && row.id < after.id)
                }.take(limit)
                .toList()

        override fun unreadCount(actor: MemberId): Long = items[actor].orEmpty().count { it.readAt == null }.toLong()

        override fun read(
            actor: MemberId,
            sourceId: UUID,
        ) {
            markRead(actor, sourceId)
        }

        override fun markRead(
            actor: MemberId,
            notificationId: UUID,
        ): Boolean {
            val list = items[actor]
            val index = list?.indexOfFirst { it.id == notificationId } ?: -1
            if (list == null || index < 0) return false
            val current = list[index]
            if (current.readAt == null) {
                list[index] = current.copy(readAt = now)
            }
            return true
        }

        override fun deleteAllForRecipient(member: MemberId) {
            items.remove(member)
        }

        override fun readAll(actor: MemberId) {
            val list = items[actor] ?: return
            for (i in list.indices) {
                if (list[i].readAt == null) {
                    list[i] = list[i].copy(readAt = now)
                }
            }
        }
    }

    private class TestPrincipalResolver : HandlerMethodArgumentResolver {
        override fun supportsParameter(parameter: MethodParameter): Boolean =
            parameter.parameterType == OAuth2AuthenticatedPrincipal::class.java

        override fun resolveArgument(
            parameter: MethodParameter,
            mavContainer: ModelAndViewContainer?,
            webRequest: NativeWebRequest,
            binderFactory: WebDataBinderFactory?,
        ): Any? {
            val raw = webRequest.getHeader(MEMBER_HEADER) ?: return null
            return object : OAuth2AuthenticatedPrincipal {
                override fun getName(): String = raw

                override fun getAttributes(): Map<String, Any> = emptyMap()

                override fun getAuthorities(): Collection<GrantedAuthority> = emptyList()
            }
        }
    }

    private companion object {
        const val MEMBER_HEADER = "X-Test-Member"
    }
}
