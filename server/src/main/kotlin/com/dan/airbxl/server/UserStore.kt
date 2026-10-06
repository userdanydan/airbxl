package com.dan.airbxl.server

import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.Settings
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

/**
 * Données par utilisateur (uid = identifiant du compte, voir AccountStore). Réglages et état d'alerte stockés en JSON,
 * avec la même sérialisation que le stockage local des applis.
 */
@Repository
class UserStore(private val jdbc: JdbcClient) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Réglages de l'utilisateur (null s'il n'en a jamais enregistré, ou s'ils sont illisibles). */
    fun settings(uid: String): Settings? =
        jdbc.sql("select data::text from user_settings where uid = ?").param(uid)
            .query(String::class.java).optional().orElse(null)
            ?.let { runCatching { json.decodeFromString<Settings>(it) }.getOrNull() }

    /** Enregistre (ou remplace) les réglages. */
    fun saveSettings(uid: String, s: Settings) {
        jdbc.sql(
            """insert into user_settings(uid, data, updated_at) values (?, ?::jsonb, now())
               on conflict (uid) do update set data = excluded.data, updated_at = now()"""
        ).params(uid, json.encodeToString(Settings.serializer(), s)).update()
    }

    /** État des alertes de l'utilisateur. */
    fun alertState(uid: String): AlertState? =
        jdbc.sql("select data::text from alert_states where uid = ?").param(uid)
            .query(String::class.java).optional().orElse(null)
            ?.let { runCatching { json.decodeFromString<AlertState>(it) }.getOrNull() }

    /** Enregistre l'état des alertes (après chaque passage du cron et chaque action fenêtres). */
    fun saveAlertState(uid: String, s: AlertState) {
        jdbc.sql(
            """insert into alert_states(uid, data, updated_at) values (?, ?::jsonb, now())
               on conflict (uid) do update set data = excluded.data, updated_at = now()"""
        ).params(uid, json.encodeToString(AlertState.serializer(), s)).update()
    }

    /** Un appareil n'appartient qu'à un utilisateur : on le réattribue s'il change de compte. */
    fun saveSubscription(sub: PushSubscription) {
        jdbc.sql(
            """insert into push_subscriptions(uid, kind, endpoint, p256dh, auth) values (?, ?, ?, ?, ?)
               on conflict (endpoint) do update
               set uid = excluded.uid, kind = excluded.kind, p256dh = excluded.p256dh, auth = excluded.auth"""
        ).params(listOf(sub.uid, sub.kind.name, sub.endpoint, sub.p256dh, sub.auth)).update()
    }

    /** Désabonnement demandé par l'utilisateur (seulement ses propres appareils). */
    fun deleteSubscription(uid: String, endpoint: String) {
        jdbc.sql("delete from push_subscriptions where uid = ? and endpoint = ?").params(uid, endpoint).update()
    }

    /** Suppression d'un abonnement expiré, signalé par le service de push (quel que soit son propriétaire). */
    fun deleteSubscription(endpoint: String) {
        jdbc.sql("delete from push_subscriptions where endpoint = ?").param(endpoint).update()
    }

    /** Appareils de l'utilisateur, dans l'ordre d'abonnement. */
    fun subscriptions(uid: String): List<PushSubscription> =
        jdbc.sql("select uid, kind, endpoint, p256dh, auth from push_subscriptions where uid = ? order by id")
            .param(uid)
            .query { rs, _ ->
                PushSubscription(
                    rs.getString("uid"), PushKind.valueOf(rs.getString("kind")), rs.getString("endpoint"),
                    rs.getString("p256dh"), rs.getString("auth"),
                )
            }.list()

    /** Utilisateurs à notifier (au moins un appareil abonné). */
    fun usersWithSubscriptions(): List<String> =
        jdbc.sql("select distinct uid from push_subscriptions order by uid").query(String::class.java).list().filterNotNull()

    /** Droit à l'effacement (RGPD) : tout part en cascade. */
    @Transactional
    fun deleteUser(uid: String) {
        jdbc.sql("delete from users where uid = ?").param(uid).update()
    }
}
