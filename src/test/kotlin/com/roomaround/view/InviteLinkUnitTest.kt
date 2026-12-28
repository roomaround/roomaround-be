// 초대 링크 요청 역직렬화 검증과 응답 변환 규칙을 단위 테스트한다.
package com.roomaround.view

import com.roomaround.party.InviteLinkIssued
import com.roomaround.party.InviteLinkPreview
import com.roomaround.party.InvitePreviewAvailability
import com.roomaround.view.internal.InviteCodeBody
import com.roomaround.view.internal.toResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

internal class InviteLinkUnitTest {
    private val mapper = ObjectMapper()

    @Test
    fun `유효한 토큰은 정상 역직렬화된다`() {
        val body = mapper.readValue("""{"token":"demo-link-token"}""", InviteCodeBody::class.java)
        assertEquals("demo-link-token", body.token)
    }

    @Test
    fun `공백, 널 문자, 길이 초과, 추가 필드가 포함된 토큰 요청은 거부한다`() {
        val invalidPayloads =
            listOf(
                """{"token":""}""",
                """{"token":"   "}""",
                """{"token":"bad\u0000token"}""",
                """{"token":"${"a".repeat(513)}"}""",
                """{"token":"valid","extra":1}""",
                """{}""",
            )
        invalidPayloads.forEach { json ->
            assertThrows(Exception::class.java) {
                mapper.readValue(json, InviteCodeBody::class.java)
            }
        }
    }

    @Test
    fun `발급과 미리보기 도메인 모델은 계약 필드로 변환된다`() {
        val id = UUID.randomUUID()
        val expiresAt = Instant.parse("2027-01-20T09:00:00Z")
        val issued = InviteLinkIssued(id, "https://example.org/join/sample", expiresAt).toResponse()
        assertEquals(id, issued.id)
        assertEquals("https://example.org/join/sample", issued.url)
        assertEquals(expiresAt, issued.expiresAt)

        val preview =
            InviteLinkPreview("평일 추리 모임", expiresAt, 2, InvitePreviewAvailability.OPEN).toResponse()
        assertEquals("평일 추리 모임", preview.name)
        assertEquals(expiresAt, preview.expectedAt)
        assertEquals(2, preview.vacancies)
        assertEquals(InvitePreviewAvailability.OPEN, preview.availability)
    }
}
