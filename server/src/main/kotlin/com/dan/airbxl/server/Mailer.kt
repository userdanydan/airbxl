package com.dan.airbxl.server

import org.slf4j.LoggerFactory
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender

/*
 * Envoi d'e-mails (aujourd'hui : uniquement le lien « mot de passe oublié »). Interface + deux
 * implémentations : SMTP réel, ou journalisation SANS contenu quand le SMTP n'est pas configuré.
 */

/** Envoi d'un e-mail texte (sujet et corps déjà traduits). */
fun interface Mailer {
    fun send(to: String, subject: String, body: String)
}

/** Envoi SMTP (Brevo ou autre), actif dès que spring.mail.host est configuré. */
class SmtpMailer(private val sender: JavaMailSender, private val from: String) : Mailer {
    override fun send(to: String, subject: String, body: String) {
        sender.send(SimpleMailMessage().apply {
            setFrom(from); setTo(to); setSubject(subject); text = body
        })
    }
}

/**
 * Sans SMTP configuré : l'e-mail n'est PAS envoyé, et on ne journalise ni son contenu ni l'adresse complète.
 * Le corps peut contenir un secret (lien de réinitialisation = jeton valable 1 h) : l'écrire dans les logs
 * donnerait l'accès au compte à quiconque lit les logs (hébergeur, outil de logs, capture d'écran…).
 * Avertissement en WARN : en production, c'est une erreur de configuration (variables SPRING_MAIL_*).
 */
class LoggingMailer : Mailer {
    private val log = LoggerFactory.getLogger(javaClass)
    override fun send(to: String, subject: String, body: String) {
        log.warn("E-mail NON envoyé (SMTP non configuré) à {} : « {} »", maskEmail(to), subject)
    }
}

/** « dan@example.be » → « d***@example.be » : assez pour diagnostiquer, sans exposer l'adresse (RGPD). */
fun maskEmail(email: String): String {
    val at = email.indexOf('@')
    return if (at <= 0) "***" else email.first() + "***" + email.substring(at)
}
