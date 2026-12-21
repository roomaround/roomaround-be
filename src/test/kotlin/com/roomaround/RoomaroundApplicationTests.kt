// PostgreSQL과 연결한 서버의 헬스 체크와 OpenAPI 문서 생성을 검증한다.
package com.roomaround

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.nio.file.Files
import java.nio.file.Path

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
class RoomaroundApplicationTests(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun `데이터베이스가 연결되면 서버 상태가 정상이다`() {
        mvc.get("/actuator/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
            jsonPath("$.components") { doesNotExist() }
        }
    }

    @Test
    fun `OpenAPI 문서를 추출하고 운영 엔드포인트를 제외한다`() {
        val response =
            mvc
                .get("/v3/api-docs")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.openapi") { isString() }
                    jsonPath("$.paths['/actuator/health']") { doesNotExist() }
                }.andReturn()
                .response
        val output = Path.of("build", "test-results", "test", "mobile-api.json")
        Files.createDirectories(output.parent)
        Files.write(output, response.contentAsByteArray)
    }
}
