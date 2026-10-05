package com.dan.airbxl.server

import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.Duration
import java.util.UUID

data class TokenPair(val accessToken: String, val refreshToken: String, val expiresIn: Long, val tokenType: String = "Bearer")

@Service
class AuthService(
    private val accounts: AccountStore,
    private val tokens: TokenService,
    private val passwords: PasswordEncoder,
    private val mailer: Mailer,
    private val props: AirbxlProperties,
    private val clock: Clock,
) {
    companion object {
        const val MIN_PASSWORD = 10
        const val MAX_PASSWORD = 128
        const val LOCK_AFTER_FAILURES = 5
        val LOCK_DURATION: Duration = Duration.ofMinutes(15)
        val REFRESH_TTL: Duration = Duration.ofDays(30)
        val RESET_TTL: Duration = Duration.ofHours(1)
        private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }

    /** Hash d'un mot de passe aléatoire, pour égaliser le temps de réponse des e-mails inconnus. */
    private val dummyHash: String by lazy { passwords.encode(UUID.randomUUID().toString())!! }

    private fun badRequest(msg: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, msg)
    private fun unauthorized() = ResponseStatusException(HttpStatus.UNAUTHORIZED, "Identifiants invalides")

    private fun checkPassword(password: String) {
        if (password.length !in MIN_PASSWORD..MAX_PASSWORD) {
            throw badRequest("Le mot de passe doit faire entre $MIN_PASSWORD et $MAX_PASSWORD caractères")
        }
    }

    @Transactional
    fun register(email: String, password: String): TokenPair {
        val normalized = email.trim()
        if (!EMAIL.matches(normalized) || normalized.length > 254) throw badRequest("Adresse e-mail invalide")
        checkPassword(password)
        val uid = accounts.create(normalized, passwords.encode(password)!!)
            ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Un compte existe déjà avec cette adresse")
        return issue(uid, UUID.randomUUID())
    }

    /** Même réponse si l'e-mail est inconnu ou le mot de passe faux (pas d'énumération des comptes). */
    @Transactional(noRollbackFor = [ResponseStatusException::class])
    fun login(email: String, password: String): TokenPair {
        val account = accounts.byEmail(email.trim())
        if (account == null) {
            passwords.matches(password, dummyHash) // temps de réponse comparable
            throw unauthorized()
        }
        val now = clock.instant()
        if (account.lockedUntil?.isAfter(now) == true) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Trop d'essais, réessayez dans 15 minutes")
        }
        if (!passwords.matches(password, account.passwordHash)) {
            accounts.recordFailedLogin(account.uid, LOCK_AFTER_FAILURES, now.plus(LOCK_DURATION))
            throw unauthorized()
        }
        accounts.resetFailedLogins(account.uid)
        return issue(account.uid, UUID.randomUUID())
    }

    /** Rotation : l'ancien jeton est révoqué ; s'il l'était déjà, la session est compromise. */
    @Transactional(noRollbackFor = [ResponseStatusException::class])
    fun refresh(refreshToken: String): TokenPair {
        val hash = tokens.hash(refreshToken)
        val row = accounts.refreshToken(hash) ?: throw unauthorized()
        val now = clock.instant()
        if (!accounts.revokeRefreshToken(hash, now)) {
            accounts.revokeFamily(row.family, now)
            throw unauthorized()
        }
        if (row.expiresAt.isBefore(now)) throw unauthorized()
        return issue(row.uid, row.family)
    }

    @Transactional
    fun logout(refreshToken: String) {
        val hash = tokens.hash(refreshToken)
        accounts.refreshToken(hash)?.let { accounts.revokeFamily(it.family, clock.instant()) }
    }

    /** Toujours silencieux pour l'appelant : on ne révèle pas si l'adresse a un compte. */
    @Transactional
    fun requestPasswordReset(email: String) {
        val account = accounts.byEmail(email.trim()) ?: return
        val token = tokens.opaqueToken()
        accounts.savePasswordResetToken(tokens.hash(token), account.uid, clock.instant().plus(RESET_TTL))
        mailer.send(
            account.email,
            "AirBXL : réinitialisation du mot de passe",
            "Pour choisir un nouveau mot de passe, ouvrez ce lien (valable 1 heure) :\n" +
                "${props.webBaseUrl}/#reset=$token\n\nSi vous n'êtes pas à l'origine de cette demande, ignorez ce message.",
        )
    }

    /** Nouveau mot de passe ⇒ toutes les sessions existantes sont fermées. */
    @Transactional
    fun resetPassword(token: String, newPassword: String) {
        checkPassword(newPassword)
        val now = clock.instant()
        val uid = accounts.consumePasswordResetToken(tokens.hash(token), now)
            ?: throw badRequest("Lien invalide ou expiré")
        accounts.updatePassword(uid, passwords.encode(newPassword)!!)
        accounts.revokeAllRefreshTokens(uid, now)
    }

    private fun issue(uid: String, family: UUID): TokenPair {
        val refresh = tokens.opaqueToken()
        accounts.saveRefreshToken(tokens.hash(refresh), uid, family, clock.instant().plus(REFRESH_TTL))
        return TokenPair(tokens.accessToken(uid), refresh, tokens.accessTokenTtl.seconds)
    }
}
