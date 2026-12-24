// 지명 초대 HTTP 경로의 오류 코드, 복구 헤더와 nullable 열거형 스키마를 OpenAPI에 명시한다.
package com.roomaround.view.internal

import com.roomaround.party.InvitationExpiresReason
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
internal class InvitationHttpContract {
    @Bean
    fun invitationErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == InvitationHttpApi::class.java) {
                val responses = operation.responses
                responses["400"] =
                    problem(
                        if (operation.operationId == "partyInvitations") {
                            "INVALID_REQUEST, INVALID_CURSOR"
                        } else {
                            "INVALID_REQUEST"
                        },
                    )
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["403"] = problem("FORBIDDEN")
                responses["404"] = problem("NOT_FOUND")
                responses["500"] = problem("INTERNAL_ERROR")
                when (operation.operationId) {
                    "findInvitee" -> {
                        responses["429"] =
                            problem("RATE_LIMITED")
                                .addHeaderObject("Retry-After", Header().schema(StringSchema()).description("초 단위"))
                    }

                    "inviteMember" -> {
                        responses["409"] = problem("INVITE_PENDING, PARTY_FULL, ALREADY_JOINED, STATE_CONFLICT")
                    }

                    "replyInvitation" -> {
                        responses["409"] = problem("PARTY_FULL, INVITE_EXPIRED, ALREADY_JOINED, STATE_CONFLICT")
                    }
                }
            }
            operation
        }

    @Bean
    fun invitationSchemaCustomizer(): OpenApiCustomizer =
        OpenApiCustomizer { openApi ->
            val inviteSchema = openApi.components?.schemas?.get("Invite") ?: return@OpenApiCustomizer
            val reasonEnum =
                StringSchema().apply {
                    enum = InvitationExpiresReason.entries.map { it.name }
                }
            val nullSchema = Schema<Any>().apply { types = setOf("null") }
            val expiresReasonSchema =
                Schema<Any>().apply {
                    anyOf = listOf(reasonEnum, nullSchema)
                }
            inviteSchema.properties?.put("expiresReason", expiresReasonSchema)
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
