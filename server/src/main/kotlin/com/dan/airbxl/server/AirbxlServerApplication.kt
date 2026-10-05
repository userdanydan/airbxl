package com.dan.airbxl.server

import com.dan.airbxl.data.AirRepository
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
}

@ConfigurationProperties("airbxl")
data class AirbxlProperties(
    /** Secret partagé avec le service de cron (en-tête X-Cron-Secret). Vide = /jobs refusé. */
    val cronSecret: String = "",
    /** Origines autorisées à appeler l'API depuis un navigateur (front Cloudflare Pages, dev local). */
    val allowedOrigins: List<String> = listOf("http://localhost:8080"),
)

fun main(args: Array<String>) {
    runApplication<AirbxlServerApplication>(*args)
}
