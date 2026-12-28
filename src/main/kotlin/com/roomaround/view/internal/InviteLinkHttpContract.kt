// 초대 링크 HTTP 경로의 오류 코드와 복구 헤더를 OpenAPI 계약에 명시한다.
package com.roomaround.view.internal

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
internal class InviteLinkHttpContract {
    @Bean
    fun inviteLinkErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == InviteLinkHttpApi::class.java) {
                val responses = operation.responses
                responses["400"] = problem("INVALID_REQUEST")
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["404"] = problem("NOT_FOUND")
                responses["500"] = problem("INTERNAL_ERROR")
                when (operation.operationId) {
                    "issueInviteLink" -> {
                        responses["403"] = problem("FORBIDDEN")
                        responses["409"] = problem("STATE_CONFLICT")
                    }

                    "previewInvite" -> {
                        operation.security =
                            listOf(
                                SecurityRequirement(),
                                SecurityRequirement().addList("serviceToken"),
                            )
                        responses["429"] =
                            problem("RATE_LIMITED")
                                .addHeaderObject("Retry-After", Header().schema(StringSchema()).description("초 단위"))
                    }

                    "joinWithLink" -> {
                        responses["403"] = problem("FORBIDDEN")
                        responses["409"] = problem("PARTY_FULL, INVITE_EXPIRED, STATE_CONFLICT")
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
