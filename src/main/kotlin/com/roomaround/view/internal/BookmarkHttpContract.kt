// 테마 찜 경로의 인증, 정상 상태 코드와 오류 응답을 OpenAPI에 명시한다.
package com.roomaround.view.internal

import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType

@Configuration(proxyBeanMethods = false)
internal class BookmarkHttpContract {
    @Bean
    fun bookmarkErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == BookmarkHttpApi::class.java) {
                operation.responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                operation.responses["403"] = problem("FORBIDDEN")
                operation.responses["500"] = problem("INTERNAL_ERROR")
                when (handler.method.name) {
                    "bookmarks" -> {
                        checkNotNull(operation.responses["200"]).description = "성공"
                        operation.responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                    }

                    "addBookmark", "removeBookmark" -> {
                        operation.responses.remove("200")
                        operation.responses["204"] = ApiResponse().description("완료, 본문 없음")
                        operation.responses["400"] = problem("INVALID_REQUEST")
                        operation.responses["404"] = problem("NOT_FOUND")
                    }
                }
            }
            operation
        }

    private fun problem(description: String): ApiResponse {
        val schema = Schema<Any>().`$ref`("#/components/schemas/ApiProblem")
        val body =
            io.swagger.v3.oas.models.media
                .MediaType()
                .schema(schema)
        return ApiResponse()
            .description(description)
            .content(Content().addMediaType(MediaType.APPLICATION_PROBLEM_JSON_VALUE, body))
    }
}
