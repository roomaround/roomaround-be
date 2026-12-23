// 공지가 설정되지 않은 기본 상태에서 빈 목록과 404 상세 응답을 검증한다.
package com.roomaround.notification.internal.notice

import com.roomaround.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.util.UUID

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class ServiceNoticeEmptyApiTest(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun `공지 미설정 시 게스트는 빈 목록을 받고 없는 공지는 404를 받는다`() {
        mvc.get("/api/v1/notices").andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_JSON) }
            jsonPath("$.items") { isArray() }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.nextCursor") { value(null) }
        }
        mvc.get("/api/v1/notices/${UUID.randomUUID()}").andExpect {
            status { isNotFound() }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
        mvc.get("/api/v1/notices/not-a-uuid").andExpect {
            status { isBadRequest() }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.code") { value("INVALID_REQUEST") }
        }
    }
}
