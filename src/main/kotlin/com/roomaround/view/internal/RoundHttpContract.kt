// 추천 회차 HTTP 경로의 오류 코드를 OpenAPI에 명시한다.
package com.roomaround.view.internal

import io.swagger.v3.oas.models.headers.Header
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
internal class RoundHttpContract {
    @Bean
    fun roundReasonSchema(): OpenApiCustomizer =
        OpenApiCustomizer { api ->
            val response = api.components?.schemas?.get("RoundResponse") ?: return@OpenApiCustomizer
            val reason =
                Schema<Any>().anyOf(
                    listOf(
                        StringSchema()._enum(RoundReason.entries.map { it.name }),
                        Schema<Any>().types(setOf("null")),
                    ),
                )
            response.properties?.set("reason", reason)
        }

    @Bean
    fun roundErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == RoundHttpApi::class.java) {
                val responses = operation.responses
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["403"] = problem("FORBIDDEN")
                responses["404"] = problem("NOT_FOUND")
                responses["500"] = problem("INTERNAL_ERROR")
                when (operation.operationId) {
                    "recommendThemes" -> {
                        responses["400"] = problem("INVALID_REQUEST")
                        responses["409"] = problem("STALE_ROUND, STATE_CONFLICT")
                    }

                    "roundHistory" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                    }

                    "roundDetail" -> {
                        responses["400"] = problem("INVALID_REQUEST")
                    }

                    "selectTheme" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_CANDIDATE")
                        responses["409"] = problem("STALE_ROUND, STATE_CONFLICT")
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
