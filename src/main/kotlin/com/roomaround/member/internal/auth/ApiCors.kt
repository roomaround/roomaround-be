// 환경별 프론트엔드 출처에서 인증 API에 접근할 수 있도록 CORS 정책을 정의한다.
package com.roomaround.member.internal.auth

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import java.time.Duration

@Configuration(proxyBeanMethods = false)
internal class ApiCors {
    @Bean
    fun corsConfigurationSource(environment: Environment): CorsConfigurationSource {
        val config = CorsConfiguration()
        config.allowedOriginPatterns =
            if (environment.acceptsProfiles(Profiles.of("dev & !prod", "local & !prod"))) {
                listOf("https://roomaround.kr", "http://localhost:[*]", "http://127.0.0.1:[*]")
            } else {
                listOf("https://roomaround.kr")
            }
        config.allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        config.allowedHeaders = listOf("Authorization", "Content-Type")
        config.allowCredentials = false
        config.maxAge = Duration.ofHours(1).seconds
        return UrlBasedCorsConfigurationSource().apply { registerCorsConfiguration("/api/**", config) }
    }
}
