package com.dan.airbxl.server

import com.dan.airbxl.logic.AlertMessage
import org.slf4j.LoggerFactory

enum class PushKind { WEB_PUSH, FCM }

data class PushSubscription(
    val uid: String,
    val kind: PushKind,
    /** URL Web Push, ou jeton d'enregistrement FCM. */
    val endpoint: String,
    val p256dh: String? = null,
    val auth: String? = null,
)

enum class SendResult { OK, GONE, FAILED }

/** Envoi d'une notification à un appareil. GONE = abonnement expiré, à supprimer. */
fun interface Notifier {
    fun send(subscription: PushSubscription, message: AlertMessage): SendResult
}

/** En attendant Web Push / FCM : journalise seulement. */
class LoggingNotifier : Notifier {
    private val log = LoggerFactory.getLogger(javaClass)
    override fun send(subscription: PushSubscription, message: AlertMessage): SendResult {
        log.info("Notification {} → {} : {}", subscription.kind, subscription.uid, message.title)
        return SendResult.OK
    }
}
