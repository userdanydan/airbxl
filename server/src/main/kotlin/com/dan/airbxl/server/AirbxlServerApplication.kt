package com.dan.airbxl.server

import com.dan.airbxl.data.AirRepository
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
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

/**
 * Démarrage du serveur Spring Boot et choix des implémentations (« beans ») : chaque `@Bean` ci-dessous
 * dit quelle classe concrète utiliser pour une interface. Les tests remplacent certaines d'entre elles
 * (horloge réglable, faux envoi de notifications et d'e-mails : voir TestInfra).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
class AirbxlServerApplication {
    /** Horloge de tout le serveur : injectée partout (jamais `Instant.now()` direct) pour que les tests puissent avancer le temps. */
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /** Même client API que les applis (logique de :core). */
    @Bean
    fun airRepository(): AirRepository = AirRepository()

    /**
     * Lecture de la page de Sciensano (comptages de pollens, voir PollenService). Délais courts : une page
     * de Sciensano lente ne doit pas bloquer `GET /pollen` ni le cron (on sert alors la récolte précédente).
     */
    @Bean
    fun sciensanoClient(): SciensanoClient = SciensanoClient(HttpClient {
        // Pas de redirection suivie : l'adresse lue reste exactement celle du code (pas de détour vers un autre hôte).
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 30_000
        }
    })

    /** Envoi des notifications : pour l'instant journalisation seulement (Web Push à venir). */
    @Bean
    fun notifier(): Notifier = LoggingNotifier()

    /**
     * Réveil anticipé du cron (voir CronWaker) : appelle le « /wake » du Worker Cloudflare quand un utilisateur
     * ouvre ses fenêtres, s'abonne ou change ses réglages. URL vide (dév, tests) = ne fait rien.
     */
    @Bean
    fun cronWaker(props: AirbxlProperties): CronWaker = HttpCronWaker(props.cronWakeUrl, props.cronSecret)

    /** Hachage des mots de passe : BCrypt, préfixé ({bcrypt}…) pour pouvoir changer d'algorithme plus tard sans casser les anciens. */
    @Bean
    fun passwordEncoder(): PasswordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()

    /** Vérification des jetons d'accès émis par ce serveur (voir TokenService). */
    @Bean
    fun jwtDecoder(props: AirbxlProperties, clock: Clock): JwtDecoder = airbxlJwtDecoder(props.jwtSecret, clock)

    /** Envoi d'e-mails : SMTP si `spring.mail.host` est configuré, sinon simple avertissement dans les logs (sans le contenu). */
    @Bean
    fun mailer(sender: ObjectProvider<JavaMailSender>, props: AirbxlProperties): Mailer =
        sender.ifAvailable?.let { SmtpMailer(it, props.mailFrom) } ?: LoggingMailer()
}

/** Réglages propres à AirBXL (`airbxl.*` dans application.yaml), fournis par variables d'environnement en production. */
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

/** Point d'entrée du programme (java -jar server.jar). */
fun main(args: Array<String>) {
    runApplication<AirbxlServerApplication>(*args)
}
