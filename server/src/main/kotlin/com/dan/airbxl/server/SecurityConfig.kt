package com.dan.airbxl.server

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

/**
 * - /auth : public (inscription, connexion, rafraîchissement, mot de passe oublié).
 * - /api : jeton d'accès émis par ce serveur (JWT HS256, voir TokenService) obligatoire.
 * - /jobs : protégé par le secret de cron (vérifié dans JobsController).
 * - /pollen : public, en lecture (comptages publics de Sciensano, rien de personnel).
 */
@Configuration
class SecurityConfig {
    /** Qui a accès à quoi (voir l'en-tête de la classe) ; sans session ni cookie : chaque requête porte son jeton. */
    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain = http
        .csrf { it.disable() } // API sans cookie : CSRF sans objet
        .cors { }
        .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
        .authorizeHttpRequests {
            it.requestMatchers("/actuator/health", "/auth/**", "/jobs/**").permitAll()
            it.requestMatchers(HttpMethod.GET, "/pollen").permitAll()
            it.anyRequest().authenticated()
        }
        .oauth2ResourceServer { it.jwt { } }
        .build()

    /** CORS : seuls le site AirBXL (et le dev local) peuvent appeler l'API depuis un navigateur. */
    @Bean
    fun corsConfigurationSource(props: AirbxlProperties): CorsConfigurationSource =
        UrlBasedCorsConfigurationSource().apply {
            val cors = CorsConfiguration().apply {
                allowedOrigins = props.allowedOrigins
                allowedMethods = listOf("GET", "PUT", "POST", "DELETE")
                allowedHeaders = listOf("Authorization", "Content-Type")
                maxAge = 3600
            }
            registerCorsConfiguration("/api/**", cors)
            registerCorsConfiguration("/auth/**", cors)
            registerCorsConfiguration("/pollen", cors)
        }
}
