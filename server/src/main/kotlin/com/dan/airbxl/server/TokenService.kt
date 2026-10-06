package com.dan.airbxl.server

import com.nimbusds.jose.jwk.source.ImmutableSecret
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

const val JWT_ISSUER = "airbxl"

/** Clé HMAC de signature, refusée si trop courte (le serveur ne démarre pas avec une clé faible). */
fun jwtKey(secret: String): SecretKeySpec {
    require(secret.toByteArray().size >= 32) { "airbxl.jwt-secret doit faire au moins 32 octets" }
    return SecretKeySpec(secret.toByteArray(), "HmacSHA256")
}

/** Vérifie les jetons d'accès émis par ce serveur (signature HS256, émetteur, expiration). */
fun airbxlJwtDecoder(secret: String, clock: Clock): JwtDecoder =
    NimbusJwtDecoder.withSecretKey(jwtKey(secret)).macAlgorithm(MacAlgorithm.HS256).build().apply {
        setJwtValidator(
            JwtValidators.createDefaultWithValidators(
                org.springframework.security.oauth2.jwt.JwtTimestampValidator().apply { setClock(clock) },
                org.springframework.security.oauth2.jwt.JwtIssuerValidator(JWT_ISSUER),
            )
        )
    }

/** Jetons d'accès JWT (courts) et secrets opaques (refresh, réinitialisation). */
@Service
class TokenService(props: AirbxlProperties, private val clock: Clock) {
    private val encoder = NimbusJwtEncoder(ImmutableSecret(jwtKey(props.jwtSecret)))
    private val random = SecureRandom()

    val accessTokenTtl: Duration = Duration.ofMinutes(15)

    /** Jeton d'accès signé pour [uid], valable 15 min : court, pour limiter les dégâts s'il est volé. */
    fun accessToken(uid: String): String {
        val now = clock.instant()
        val claims = JwtClaimsSet.builder()
            .issuer(JWT_ISSUER).subject(uid).issuedAt(now).expiresAt(now.plus(accessTokenTtl))
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()
        return encoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue
    }

    /** 256 bits aléatoires, encodés pour une URL. */
    fun opaqueToken(): String = ByteArray(32).also(random::nextBytes)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    /** On ne stocke que le hash : une fuite de la base ne donne pas de jeton utilisable. */
    fun hash(token: String): String = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
}
