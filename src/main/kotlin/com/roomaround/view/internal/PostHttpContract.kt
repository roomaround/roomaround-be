// 게시판 HTTP 경로의 오류 코드와 복구·생성 헤더를 OpenAPI에 명시한다.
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
internal class PostHttpContract {
    @Bean
    fun postErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == PostHttpApi::class.java) {
                val responses = operation.responses
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["403"] = problem("FORBIDDEN")
                responses["500"] = problem("INTERNAL_ERROR")
                when (operation.operationId) {
                    "listPosts" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                    }

                    "publishPost" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_SCHEDULE, INVALID_CAPACITY")
                        responses["409"] = problem("STATE_CONFLICT")
                        checkNotNull(responses["201"]).addHeaderObject("Location", Header().schema(StringSchema()))
                    }

                    "getPost" -> {
                        responses["400"] = problem("INVALID_REQUEST")
                        responses["404"] = problem("NOT_FOUND")
                    }

                    "editPost" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_SCHEDULE, INVALID_CAPACITY")
                        responses["404"] = problem("NOT_FOUND")
                        responses["409"] = problem("STATE_CONFLICT")
                    }

                    "deletePost", "closeRecruitment" -> {
                        responses["400"] = problem("INVALID_REQUEST")
                        responses["404"] = problem("NOT_FOUND")
                        responses["409"] = problem("STATE_CONFLICT")
                    }
                }
            }
            operation
        }

    private fun problem(description: String): ApiResponse =
        ApiResponse()
            .description(description)
            .content(
                Content().addMediaType(
                    MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    io.swagger.v3.oas.models.media
                        .MediaType()
                        .schema(Schema<Any>().`$ref`("#/components/schemas/ApiProblem")),
                ),
            )
}
