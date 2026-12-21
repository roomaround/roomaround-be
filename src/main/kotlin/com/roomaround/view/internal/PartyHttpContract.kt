// 파티 HTTP 경로의 오류 코드와 복구 헤더를 OpenAPI에 명시한다.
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
internal class PartyHttpContract {
    @Bean
    fun partyErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == PartyHttpApi::class.java) {
                val responses = operation.responses
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["403"] = problem("FORBIDDEN")
                responses["500"] = problem("INTERNAL_ERROR")
                val name = operation.operationId
                if (name == "getParty") responses["400"] = problem("INVALID_REQUEST")
                if (name == "myParties") {
                    responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                }
                if (name == "getParty" || name == "editParty") {
                    responses["404"] = problem("NOT_FOUND")
                }
                if (name == "createParty" || name == "editParty") {
                    responses["400"] = problem("INVALID_REQUEST, INVALID_SCHEDULE, INVALID_CAPACITY, INVALID_REGION")
                    responses["409"] =
                        problem(if (name == "editParty") "STATE_CONFLICT, CONFIRM_INVALIDATION" else "STATE_CONFLICT")
                }
                if (name == "createParty") {
                    checkNotNull(responses["201"]).addHeaderObject("Location", Header().schema(StringSchema()))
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
