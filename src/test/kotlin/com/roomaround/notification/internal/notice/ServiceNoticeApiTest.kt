// 공개 서비스 공지 목록의 커서 페이지네이션, 본문 제외, 상세 조회와 오류 응답을 검증한다.
package com.roomaround.notification.internal.notice

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.MemberTestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "roomaround.notices.items[0].id=00000000-0000-4000-8000-000000000001",
        "roomaround.notices.items[0].title=오래된 공지",
        "roomaround.notices.items[0].body=오래된 본문",
        "roomaround.notices.items[0].published-at=2026-12-20T09:00:00Z",
        "roomaround.notices.items[0].published=true",
        "roomaround.notices.items[1].id=00000000-0000-4000-8000-000000000002",
        "roomaround.notices.items[1].title=비공개 공지",
        "roomaround.notices.items[1].body=비공개 본문",
        "roomaround.notices.items[1].published-at=2026-12-22T09:00:00Z",
        "roomaround.notices.items[1].published=false",
        "roomaround.notices.items[2].id=00000000-0000-4000-8000-000000000003",
        "roomaround.notices.items[2].title=동일 시각 낮은 ID 공지",
        "roomaround.notices.items[2].body=본문 3",
        "roomaround.notices.items[2].published-at=2026-12-21T09:00:00Z",
        "roomaround.notices.items[2].published=true",
        "roomaround.notices.items[3].id=00000000-0000-4000-8000-000000000004",
        "roomaround.notices.items[3].title=동일 시각 높은 ID 공지",
        "roomaround.notices.items[3].body=본문 4",
        "roomaround.notices.items[3].published-at=2026-12-21T09:00:00Z",
        "roomaround.notices.items[3].published=true",
    ],
)
@AutoConfigureMockMvc
@Transactional
internal class ServiceNoticeApiTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Test
    fun `목록은 공개 공지만 최신순으로 반환하고 본문을 제외한다`() {
        val firstRes =
            mvc
                .get("/api/v1/notices") {
                    param("limit", "2")
                }.andExpect {
                    status { isOk() }
                    content { contentTypeCompatibleWith(MediaType.APPLICATION_JSON) }
                    jsonPath("$.items.length()") { value(2) }
                    jsonPath("$.items[0].id") { value(ID_4) }
                    jsonPath("$.items[0].title") { value("동일 시각 높은 ID 공지") }
                    jsonPath("$.items[0].publishedAt") { value("2026-12-21T09:00:00Z") }
                    jsonPath("$.items[0].body") { doesNotExist() }
                    jsonPath("$.items[1].id") { value(ID_3) }
                    jsonPath("$.nextCursor") { isString() }
                }.andReturn()
                .response
        val cursor = mapper.readTree(firstRes.contentAsByteArray)["nextCursor"].asString()

        mvc
            .get("/api/v1/notices") {
                param("cursor", cursor)
                param("limit", "2")
            }.andExpect {
                status { isOk() }
                jsonPath("$.items.length()") { value(1) }
                jsonPath("$.items[0].id") { value(ID_1) }
                jsonPath("$.nextCursor") { value(null) }
            }
    }

    @Test
    fun `인증된 회원도 동일한 공개 공지 목록과 상세를 조회할 수 있다`() {
        val member = UUID.randomUUID()
        db.update(
            "insert into member_account(id,nickname,email,auth_status) values (?,?,?,'ACTIVE')",
            member,
            "notice-reader",
            "$member@example.org",
        )
        val token = sessions.accessToken(member)
        mvc
            .get("/api/v1/notices") {
                header("Authorization", "Bearer $token")
            }.andExpect {
                status { isOk() }
                jsonPath("$.items.length()") { value(3) }
                jsonPath("$.nextCursor") { value(null) }
            }
        mvc
            .get("/api/v1/notices/$ID_4") {
                header("Authorization", "Bearer $token")
            }.andExpect {
                status { isOk() }
                jsonPath("$.notice.id") { value(ID_4) }
                jsonPath("$.notice.title") { value("동일 시각 높은 ID 공지") }
                jsonPath("$.notice.publishedAt") { value("2026-12-21T09:00:00Z") }
                jsonPath("$.body") { value("본문 4") }
            }
    }

    @Test
    fun `미공개·미존재 공지는 404이고 잘못된 UUID·커서·limit은 400이다`() {
        problem("/api/v1/notices/$ID_2", 404, "NOT_FOUND")
        problem("/api/v1/notices/00000000-0000-4000-8000-000000000099", 404, "NOT_FOUND")
        problem("/api/v1/notices/not-a-uuid", 400, "INVALID_REQUEST")
        problem("/api/v1/notices/0-0-0-0-0", 400, "INVALID_REQUEST")
        problem("/api/v1/notices", 400, "INVALID_CURSOR", mapOf("cursor" to ""))
        problem("/api/v1/notices", 400, "INVALID_CURSOR", mapOf("cursor" to "tampered"))
        problem("/api/v1/notices", 400, "INVALID_REQUEST", mapOf("limit" to "0"))
        problem("/api/v1/notices", 400, "INVALID_REQUEST", mapOf("limit" to "51"))
        problem("/api/v1/notices", 400, "INVALID_REQUEST", mapOf("limit" to "abc"))
    }

    @Test
    fun `springdoc OpenAPI 문서에 공지 두 경로와 스키마가 노출된다`() {
        val response =
            mvc
                .get("/v3/api-docs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
        val api = mapper.readTree(response.contentAsByteArray)
        val listOp = api["paths"]["/api/v1/notices"]["get"]
        val detailOp = api["paths"]["/api/v1/notices/{noticeId}"]["get"]
        assertEquals("serviceNotices", listOp["operationId"].asString())
        assertEquals("noticeDetail", detailOp["operationId"].asString())
        assertTrue(listOp["security"].isEmpty)
        assertTrue(detailOp["security"].isEmpty)
        assertEquals(
            setOf("200", "400", "500"),
            listOp["responses"].propertyNames().toSet(),
        )
        assertEquals(
            setOf("200", "400", "404", "500"),
            detailOp["responses"].propertyNames().toSet(),
        )
        val schemas = api["components"]["schemas"]
        assertTrue(schemas.has("NoticeCard"))
        assertTrue(schemas.has("NoticeCardPage"))
        assertTrue(schemas.has("Notice"))
    }

    private fun problem(
        path: String,
        statusCode: Int,
        code: String,
        params: Map<String, String> = emptyMap(),
    ) {
        mvc
            .get(path) {
                params.forEach { (key, value) -> param(key, value) }
            }.andExpect {
                status { isEqualTo(statusCode) }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.status") { value(statusCode) }
                jsonPath("$.code") { value(code) }
                jsonPath("$.requestId") { isString() }
                jsonPath("$.errors") { isArray() }
            }
    }

    private companion object {
        const val ID_1 = "00000000-0000-4000-8000-000000000001"
        const val ID_2 = "00000000-0000-4000-8000-000000000002"
        const val ID_3 = "00000000-0000-4000-8000-000000000003"
        const val ID_4 = "00000000-0000-4000-8000-000000000004"
    }
}
