package com.dan.airbxl.server

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/*
 * Accès à la base pour les COMPTES : utilisateurs, jetons de rafraîchissement (sessions) et jetons de
 * réinitialisation de mot de passe. SQL explicite (JdbcClient), un appel = une requête lisible.
 * Les jetons ne sont jamais stockés en clair, seulement leur hash SHA-256 (voir TokenService.hash).
 * Les données de l'utilisateur (réglages, alertes, abonnements) sont dans UserStore.
 */

/** Un compte tel que stocké : identifiant (uid), adresse e-mail et hash BCrypt du mot de passe (jamais le mot de passe). */
data class Account(
    val uid: String,
    val email: String,
    val passwordHash: String,
)

/** Un jeton de rafraîchissement stocké : à qui, de quelle session (famille), jusqu'à quand, et s'il a été révoqué. */
data class RefreshTokenRow(val uid: String, val family: UUID, val expiresAt: Instant, val revokedAt: Instant?)

/** Comptes, jetons de rafraîchissement et de réinitialisation (hashés). */
@Repository
class AccountStore(private val jdbc: JdbcClient) {

    /** null si l'e-mail est déjà pris. */
    fun create(email: String, passwordHash: String): String? {
        val uid = UUID.randomUUID().toString()
        val inserted = jdbc.sql(
            "insert into users(uid, email, password_hash) values (?, ?, ?) on conflict do nothing"
        ).params(uid, email, passwordHash).update()
        return uid.takeIf { inserted == 1 }
    }

    /** Compte d'une adresse, sans tenir compte des majuscules (« Dan@… » = « dan@… »). */
    fun byEmail(email: String): Account? =
        jdbc.sql("select uid, email, password_hash from users where lower(email) = lower(?)")
            .param(email).query { rs, _ ->
                Account(rs.getString(1), rs.getString(2), rs.getString(3))
            }.optional().orElse(null)

    /** Nouveau mot de passe (déjà haché) après une réinitialisation. */
    fun updatePassword(uid: String, passwordHash: String) {
        jdbc.sql("update users set password_hash = ? where uid = ?")
            .params(passwordHash, uid).update()
    }

    /** Enregistre un nouveau jeton de rafraîchissement (son hash seulement) pour une session. */
    fun saveRefreshToken(hash: String, uid: String, family: UUID, expiresAt: Instant) {
        jdbc.sql("insert into refresh_tokens(token_hash, uid, family, expires_at) values (?, ?, ?, ?)")
            .params(hash, uid, family, Timestamp.from(expiresAt)).update()
    }

    /** Retrouve un jeton de rafraîchissement par son hash (null s'il n'a jamais existé ou a été purgé). */
    fun refreshToken(hash: String): RefreshTokenRow? =
        jdbc.sql("select uid, family, expires_at, revoked_at from refresh_tokens where token_hash = ?")
            .param(hash).query { rs, _ ->
                RefreshTokenRow(
                    rs.getString(1), rs.getObject(2, UUID::class.java), rs.getTimestamp(3).toInstant(),
                    rs.getTimestamp(4)?.toInstant(),
                )
            }.optional().orElse(null)

    /** Révoque un jeton s'il ne l'est pas déjà ; false = il l'était (réutilisation). */
    fun revokeRefreshToken(hash: String, at: Instant): Boolean =
        jdbc.sql("update refresh_tokens set revoked_at = ? where token_hash = ? and revoked_at is null")
            .params(Timestamp.from(at), hash).update() == 1

    /** Révoque toute une session (tous les jetons de la famille) : déconnexion, ou vol détecté. */
    fun revokeFamily(family: UUID, at: Instant) {
        jdbc.sql("update refresh_tokens set revoked_at = ? where family = ? and revoked_at is null")
            .params(Timestamp.from(at), family).update()
    }

    /** Révoque toutes les sessions d'un compte (après changement de mot de passe : déconnecte tous les appareils). */
    fun revokeAllRefreshTokens(uid: String, at: Instant) {
        jdbc.sql("update refresh_tokens set revoked_at = ? where uid = ? and revoked_at is null")
            .params(Timestamp.from(at), uid).update()
    }

    /**
     * Supprime les jetons qui ne servent plus à rien (expirés, ou révoqués depuis plus d'un jour : la
     * détection de vol n'a besoin que des révocations récentes). Sans ça, les tables grossissent sans fin.
     * Appelé à chaque passage du cron. Renvoie le nombre de lignes supprimées.
     */
    fun purgeExpiredTokens(now: Instant): Int {
        val dayAgo = Timestamp.from(now.minus(java.time.Duration.ofDays(1)))
        val refresh = jdbc.sql("delete from refresh_tokens where expires_at < ? or revoked_at < ?")
            .params(dayAgo, dayAgo).update()
        val reset = jdbc.sql("delete from password_reset_tokens where expires_at < ?").param(dayAgo).update()
        return refresh + reset
    }

    /** Enregistre un jeton de réinitialisation (hash) valable jusqu'à [expiresAt]. */
    fun savePasswordResetToken(hash: String, uid: String, expiresAt: Instant) {
        jdbc.sql("insert into password_reset_tokens(token_hash, uid, expires_at) values (?, ?, ?)")
            .params(hash, uid, Timestamp.from(expiresAt)).update()
    }

    /** Consomme un jeton de réinitialisation valide ; renvoie l'uid ou null. */
    fun consumePasswordResetToken(hash: String, now: Instant): String? =
        jdbc.sql(
            """update password_reset_tokens set used_at = ?
               where token_hash = ? and used_at is null and expires_at > ? returning uid"""
        ).params(Timestamp.from(now), hash, Timestamp.from(now)).query(String::class.java).optional().orElse(null)
}
