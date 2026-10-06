package com.dan.airbxl.server

import com.dan.airbxl.data.AirRepository
import org.springframework.beans.factory.ObjectProvider
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock

@SpringBootApplication
@ConfigurationPropertiesScan
class AirbxlServerApplication {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /** Même client API que les applis (logique de :core). */
    @Bean
    fun airRepository(): AirRepository = AirRepository()

    @Bean
    fun notifier(): Notifier = LoggingNotifier()

    /** BCrypt par défaut, préfixé ({bcrypt}…) pour pouvoir changer d'algorithme plus tard. */
    @Bean
    fun cronWaker(props: AirbxlProperties): CronWaker = HttpCronWaker(props.cronWakeUrl, props.cronSecret)

    @Bean
    fun passwordEncoder(): PasswordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()

    @Bean
    fun jwtDecoder(props: AirbxlProperties, clock: Clock): JwtDecoder = airbxlJwtDecoder(props.jwtSecret, clock)

    @Bean
    fun mailer(sender: ObjectProvider<JavaMailSender>, props: AirbxlProperties): Mailer =
        sender.ifAvailable?.let { SmtpMailer(it, props.mailFrom) } ?: LoggingMailer()
}

@ConfigurationProperties("airbxl")
data class AirbxlProperties(
    /** Secret partagé avec le service de cron (en-tête X-Cron-Secret). Vide = /jobs refusé. */
    val cronSecret: String = "",
    /** Origines autorisées à appeler l'API depuis un navigateur (front Cloudflare Pages, dev local). */
    val allowedOrigins: List<String> = listOf("http://localhost:8080"),
    /** Clé de signature des jetons d'accès (HS256, ≥ 32 octets). */
    val jwtSecret: String = "",
    /** Adresse du front, pour les liens envoyés par e-mail. */
    val webBaseUrl: String = "http://localhost:8080",
    val mailFrom: String = "AirBXL <no-reply@airbxl.local>",
    /** URL du Worker de cron (réveil à la demande, voir CronWaker). Vide = pas de réveil anticipé. */
    val cronWakeUrl: String = "",
)

fun main(args: Array<String>) {
    runApplication<AirbxlServerApplication>(*args)
}
