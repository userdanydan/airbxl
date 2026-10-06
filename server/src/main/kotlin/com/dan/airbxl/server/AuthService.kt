package com.dan.airbxl.server

import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Réponse d'une connexion : jeton d'accès (15 min), jeton de rafraîchissement (30 j), durée de validité en secondes. */
data class TokenPair(val accessToken: String, val refreshToken: String, val expiresIn: Long, val tokenType: String = "Bearer")

/**
 * Règles des comptes : inscription, connexion, sessions, mot de passe oublié. Chaque protection est
 * commentée avec la menace qu'elle couvre. Les erreurs sont des [ApiError] (clé de traduction + statut HTTP).
 */
@Service
class AuthService(
    private val accounts: AccountStore,
    private val tokens: TokenService,
    private val passwords: PasswordEncoder,
    private val mailer: Mailer,
    private val props: AirbxlProperties,
    private val clock: Clock,
    private val limiter: RateLimiter,
) {
    companion object {
        const val MIN_PASSWORD = 10
        const val MAX_PASSWORD = 128
        /** Échecs tolérés pour un même couple (IP, adresse) avant blocage temporaire. */
        const val LOCK_AFTER_FAILURES = 5
        val LOCK_DURATION: Duration = Duration.ofMinutes(15)
        /** Limites par adresse IP : freinent le bourrage sans gêner un usage normal (même foyer, même IP). */
        const val LOGINS_PER_IP = 30            // par 10 min
        const val REGISTRATIONS_PER_IP = 5      // par heure
        const val RESET_REQUESTS_PER_IP = 5     // par heure
        const val REFRESHES_PER_IP = 60         // par minute
        /** Un seul e-mail de réinitialisation par adresse sur cette durée (anti-bombardement de la boîte). */
        val RESET_EMAIL_INTERVAL: Duration = Duration.ofMinutes(5)
        val REFRESH_TTL: Duration = Duration.ofDays(30)
        /** Fenêtre où la réutilisation d'un refresh token tout juste remplacé n'est pas traitée comme un vol. */
        val REUSE_GRACE: Duration = Duration.ofSeconds(30)
        val RESET_TTL: Duration = Duration.ofHours(1)
        private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }

    /** Hash d'un mot de passe aléatoire, pour égaliser le temps de réponse des e-mails inconnus. */
    private val dummyHash: String by lazy { passwords.encode(UUID.randomUUID().toString())!! }

    /** Réponse unique pour « adresse inconnue » et « mauvais mot de passe » (ne pas révéler l'existence d'un compte). */
    private fun unauthorized() = ApiError(HttpStatus.UNAUTHORIZED, K.API_INVALID_CREDENTIALS)
    /** Trop de tentatives (429). */
    private fun tooMany() = ApiError(HttpStatus.TOO_MANY_REQUESTS, K.SERVER_TOO_MANY_ATTEMPTS)

    /** Refuse (429) au-delà de [limit] événements par [window] pour cette IP et cette action. */
    private fun throttle(action: String, ip: String, limit: Int, window: Duration) {
        if (limiter.hit("$action:$ip", window) > limit) throw tooMany()
    }

    /** 10 à 128 caractères : assez long contre la devinette, borné pour éviter un hachage BCrypt coûteux sur un texte géant. */
    private fun checkPassword(password: String) {
        if (password.length !in MIN_PASSWORD..MAX_PASSWORD) {
            throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_PASSWORD_LENGTH, MIN_PASSWORD, MAX_PASSWORD)
        }
    }

    /** Crée le compte (adresse vérifiée, mot de passe haché) et ouvre une session ; 409 si l'adresse est déjà prise. */
    @Transactional
    fun register(email: String, password: String, ip: String = "local"): TokenPair {
        throttle("register", ip, REGISTRATIONS_PER_IP, Duration.ofHours(1))
        val normalized = email.trim()
        if (!EMAIL.matches(normalized) || normalized.length > 254) throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_EMAIL_INVALID)
        checkPassword(password)
        val uid = accounts.create(normalized, passwords.encode(password)!!)
            ?: throw ApiError(HttpStatus.CONFLICT, K.SERVER_EMAIL_TAKEN)
        return issue(uid, UUID.randomUUID())
    }

    /**
     * Connexion. Protections, et la menace couverte par chacune :
     *  - même réponse si l'adresse est inconnue ou le mot de passe faux, avec un temps comparable
     *    (énumération des comptes) ;
     *  - 5 échecs pour un même couple (IP, adresse) ⇒ ce couple est bloqué 15 min (devinette de mot de
     *    passe). Clé (IP, adresse) et non adresse seule : un attaquant ne peut pas bloquer le compte de
     *    quelqu'un d'autre depuis sa propre connexion. Les adresses inconnues sont comptées pareil : le
     *    429 ne révèle donc pas qu'un compte existe ;
     *  - 30 tentatives par IP sur 10 min, toutes adresses confondues (balayage de comptes).
     */
    fun login(email: String, password: String, ip: String = "local"): TokenPair {
        throttle("login", ip, LOGINS_PER_IP, Duration.ofMinutes(10))
        val failuresKey = "login-failures:$ip:${email.trim().lowercase()}"
        if (limiter.count(failuresKey, LOCK_DURATION) >= LOCK_AFTER_FAILURES) throw tooMany()

        val account = accounts.byEmail(email.trim())
        val valid = if (account == null) {
            passwords.matches(password, dummyHash) // temps de réponse comparable
            false
        } else passwords.matches(password, account.passwordHash)
        if (!valid) {
            limiter.hit(failuresKey, LOCK_DURATION)
            throw unauthorized()
        }
        limiter.clear(failuresKey)
        return issue(account!!.uid, UUID.randomUUID())
    }

    /**
     * Rotation : l'ancien jeton est révoqué, un nouveau est émis. Réutiliser un jeton déjà révoqué
     * signale un vol (l'attaquant ou la victime utilise une copie) ⇒ toute la session est révoquée.
     * Exception : réutilisation dans les [REUSE_GRACE] qui suivent la rotation. C'est le cas légitime de
     * deux requêtes parties en même temps (deux onglets, ou réveil lent du serveur) : on refuse
     * seulement cette requête, l'appli relit le nouveau jeton et réessaie, sans déconnecter l'utilisateur.
     */
    @Transactional(noRollbackFor = [ResponseStatusException::class])
    fun refresh(refreshToken: String, ip: String = "local"): TokenPair {
        throttle("refresh", ip, REFRESHES_PER_IP, Duration.ofMinutes(1))
        val hash = tokens.hash(refreshToken)
        val row = accounts.refreshToken(hash) ?: throw unauthorized()
        val now = clock.instant()
        if (!accounts.revokeRefreshToken(hash, now)) {
            val revokedRecently = row.revokedAt?.let { Duration.between(it, now) <= REUSE_GRACE } == true
            if (!revokedRecently) accounts.revokeFamily(row.family, now)
            throw unauthorized()
        }
        if (row.expiresAt.isBefore(now)) throw unauthorized()
        return issue(row.uid, row.family)
    }

    /** Ferme la session de ce jeton (toute la famille : les jetons déjà tournés aussi). */
    @Transactional
    fun logout(refreshToken: String) {
        val hash = tokens.hash(refreshToken)
        accounts.refreshToken(hash)?.let { accounts.revokeFamily(it.family, clock.instant()) }
    }

    /**
     * Toujours silencieux pour l'appelant : on ne révèle pas si l'adresse a un compte. Au plus un e-mail
     * par adresse toutes les 5 min (sinon n'importe qui pourrait inonder une boîte et épuiser le quota
     * d'envoi gratuit), et 5 demandes par heure et par IP.
     */
    @Transactional
    fun requestPasswordReset(email: String, lang: Lang = Lang.FR, ip: String = "local") {
        throttle("reset", ip, RESET_REQUESTS_PER_IP, Duration.ofHours(1))
        if (limiter.hit("reset-email:${email.trim().lowercase()}", RESET_EMAIL_INTERVAL) > 1) return
        val account = accounts.byEmail(email.trim()) ?: return
        val token = tokens.opaqueToken()
        accounts.savePasswordResetToken(tokens.hash(token), account.uid, clock.instant().plus(RESET_TTL))
        // E-mail dans la langue de l'appli qui fait la demande (clés email.reset.*).
        val t = Tr(lang)
        mailer.send(account.email, t(K.EMAIL_RESET_SUBJECT), t(K.EMAIL_RESET_BODY, "${props.webBaseUrl}/#reset=$token"))
    }

    /** Nouveau mot de passe ⇒ toutes les sessions existantes sont fermées. */
    @Transactional
    fun resetPassword(token: String, newPassword: String) {
        checkPassword(newPassword)
        val now = clock.instant()
        val uid = accounts.consumePasswordResetToken(tokens.hash(token), now)
            ?: throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_RESET_LINK_INVALID)
        accounts.updatePassword(uid, passwords.encode(newPassword)!!)
        accounts.revokeAllRefreshTokens(uid, now)
    }

    /** Émet une paire de jetons pour une session ([family] : nouvelle à la connexion, conservée lors d'un rafraîchissement). */
    private fun issue(uid: String, family: UUID): TokenPair {
        val refresh = tokens.opaqueToken()
        accounts.saveRefreshToken(tokens.hash(refresh), uid, family, clock.instant().plus(REFRESH_TTL))
        return TokenPair(tokens.accessToken(uid), refresh, tokens.accessTokenTtl.seconds)
    }
}
