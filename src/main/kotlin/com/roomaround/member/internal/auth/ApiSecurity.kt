// 공개 경로를 한정하고 서비스 접근 토큰만으로 요청 주체를 결정한다.
package com.roomaround.member.internal.auth

import com.roomaround.api.ApiProblem
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType
import io.swagger.v3.oas.annotations.security.SecurityScheme
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import tools.jackson.databind.ObjectMapper
import java.io.File

@SecurityScheme(name = "serviceToken", type = SecuritySchemeType.HTTP, scheme = "bearer")
@Configuration(proxyBeanMethods = false)
internal class ApiSecurity(
    private val mapper: ObjectMapper,
) {
    @Bean
    fun api(
        http: HttpSecurity,
        sessions: Sessions,
    ): SecurityFilterChain =
        http
            .headers { headers ->
                System.getenv("ROOMAROUND_REVISION")?.takeIf { it.matches(Regex("[0-9a-f]{40}")) }?.let { revision ->
                    headers.addHeaderWriter { request, response ->
                        response.setHeader("X-Roomaround-Revision", revision)
                        if (request.requestURI == "/api/v1/members/me") {
                            val saved = File("/run/roomaround-status/last-good.json").lastModified()
                            response.setHeader("X-Roomaround-Completed", saved.toString())
                        }
                    }
                }
            }.cors { }
            .csrf { it.disable() }
            .logout { it.disable() }
            .requestCache { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                it.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                it.requestMatchers(HttpMethod.GET, "/actuator/health", "/v3/api-docs/**", "/swagger-ui/**").permitAll()
                it
                    .requestMatchers(HttpMethod.GET, "/api/v1/policies", "/api/v1/policies/{policy}/versions/{version}")
                    .permitAll()
                it
                    .requestMatchers(HttpMethod.GET, "/api/v1/notices", "/api/v1/notices/{noticeId}")
                    .permitAll()
                it
                    .requestMatchers(
                        HttpMethod.POST,
                        "/api/v1/auth/attempts",
                        "/api/v1/auth/login",
                        "/api/v1/auth/signup",
                        "/api/v1/auth/signup/nickname",
                        "/api/v1/auth/refresh",
                        "/api/v1/invite-links/preview",
                    ).permitAll()
                it
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/v1/catalog/filters",
                        "/api/v1/themes",
                        "/api/v1/themes/{themeId}",
                    ).permitAll()
                it.anyRequest().authenticated()
            }.oauth2ResourceServer { server ->
                server.opaqueToken { it.introspector(sessions) }
                server.authenticationEntryPoint { request, response, failure ->
                    val code =
                        when {
                            request.getHeader("Authorization") == null -> "AUTH_REQUIRED"
                            failure.message == "ACCESS_EXPIRED" -> "ACCESS_EXPIRED"
                            else -> "INVALID_TOKEN"
                        }
                    reject(response, HttpStatus.UNAUTHORIZED.value(), code)
                }
                server.accessDeniedHandler { _, response, _ ->
                    reject(response, HttpStatus.FORBIDDEN.value(), "FORBIDDEN")
                }
            }.build()

    private fun reject(
        response: HttpServletResponse,
        status: Int,
        code: String,
    ) {
        val problem = ApiProblem(status, code)
        response.status = problem.status
        problem.headers().forEach { name, values -> values.forEach { response.addHeader(name, it) } }
        mapper.writeValue(response.outputStream, problem)
    }
}
