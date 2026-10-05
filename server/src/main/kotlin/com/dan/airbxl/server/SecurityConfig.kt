package com.dan.airbxl.server

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/**
 * - /api : jeton d'identité Firebase (JWT) obligatoire, vérifié via les clés publiques Google.
 * - /jobs : protégé par le secret de cron (vérifié dans JobsController).
 */
@Configuration
class SecurityConfig {
    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain = http
        .csrf { it.disable() } // API sans cookie : CSRF sans objet
        .cors { }
        .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
        .authorizeHttpRequests {
            it.requestMatchers("/actuator/health", "/jobs/**").permitAll()
            it.anyRequest().authenticated()
        }
        .oauth2ResourceServer { it.jwt { } }
        .build()

    @Bean
    fun corsConfigurationSource(props: AirbxlProperties): CorsConfigurationSource =
        UrlBasedCorsConfigurationSource().apply {
            registerCorsConfiguration("/api/**", CorsConfiguration().apply {
                allowedOrigins = props.allowedOrigins
                allowedMethods = listOf("GET", "PUT", "POST", "DELETE")
                allowedHeaders = listOf("Authorization", "Content-Type")
                maxAge = 3600
            })
        }
}
