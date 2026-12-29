// 공개 테마 후기 경로의 선택적 인증, 오류 응답과 생성 헤더를 OpenAPI에 명시한다.
package com.roomaround.community.internal

import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import io.swagger.v3.oas.models.security.SecurityRequirement
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType

@Configuration(proxyBeanMethods = false)
internal class ReviewHttpContract {
    @Bean
    fun reviewErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == ReviewHttpApi::class.java) {
                operation.responses["500"] = problem("INTERNAL_ERROR")
                applyReviewContract(operation)
            }
            operation
        }

    private fun applyReviewContract(operation: io.swagger.v3.oas.models.Operation) {
        val responses = operation.responses
        val optionalAuth = listOf(SecurityRequirement(), SecurityRequirement().addList("serviceToken"))
        val requiredAuth = listOf(SecurityRequirement().addList("serviceToken"))
        when (operation.operationId) {
            "themeReviews" -> {
                operation.security = optionalAuth
                responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                responses["401"] = unauthorized("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                responses["404"] = problem("NOT_FOUND")
            }

            "review" -> {
                operation.security = optionalAuth
                responses["400"] = problem("INVALID_REQUEST")
                responses["401"] = unauthorized("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                responses["404"] = problem("NOT_FOUND")
            }

            "writeManualReview" -> {
                operation.security = requiredAuth
                responses["400"] = problem("INVALID_REQUEST")
                responses["401"] = unauthorized("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                responses["403"] = problem("FORBIDDEN")
                responses["404"] = problem("NOT_FOUND")
                responses["409"] = problem("STATE_CONFLICT")
                checkNotNull(responses["201"]).addHeaderObject("Location", Header().schema(StringSchema()))
            }

            "writePartyReview" -> {
                operation.security = requiredAuth
                responses["400"] = problem("INVALID_REQUEST")
                responses["401"] = unauthorized("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                responses["403"] = problem("FORBIDDEN")
                responses["404"] = problem("NOT_FOUND")
                responses["409"] = problem("REVIEW_EXISTS, NOT_FINISHED, STATE_CONFLICT, STALE_BOOKING")
                checkNotNull(responses["201"]).addHeaderObject("Location", Header().schema(StringSchema()))
            }

            "reviewFrame", "editReview" -> {
                operation.security = requiredAuth
                responses["400"] = problem("INVALID_REQUEST")
                responses["401"] = unauthorized("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                responses["403"] = problem("FORBIDDEN")
                responses["404"] = problem("NOT_FOUND")
                responses["409"] = problem("STATE_CONFLICT")
            }

            "myReviews" -> {
                operation.security = requiredAuth
                responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                responses["401"] = unauthorized("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                responses["403"] = problem("FORBIDDEN")
            }
        }
    }

    private fun unauthorized(description: String): ApiResponse =
        problem(description).addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))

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
