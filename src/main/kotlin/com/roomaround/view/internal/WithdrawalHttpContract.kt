// 회원 탈퇴 HTTP 경로의 오류 코드와 복구 헤더를 OpenAPI에 명시한다.
package com.roomaround.view.internal

import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.BooleanSchema
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType

@Configuration(proxyBeanMethods = false)
internal class WithdrawalHttpContract {
    @Bean
    fun withdrawalConfirmedSchema(): OpenApiCustomizer =
        OpenApiCustomizer { api ->
            val request = api.components?.schemas?.get("WithdrawalRequest") ?: return@OpenApiCustomizer
            request.properties["confirmed"] = BooleanSchema().apply { enum = listOf(true) }
        }

    @Bean
    fun withdrawalErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == WithdrawalHttpApi::class.java) {
                val responses = operation.responses
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["403"] = problem("FORBIDDEN")
                responses["500"] = problem("INTERNAL_ERROR")
                if (operation.operationId == "withdraw") {
                    responses["400"] = problem("INVALID_REQUEST")
                    responses["409"] = problem("OWNER_ACTION_REQUIRED, STATE_CONFLICT")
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
