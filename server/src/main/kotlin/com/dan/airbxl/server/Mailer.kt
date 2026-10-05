package com.dan.airbxl.server

import org.slf4j.LoggerFactory
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender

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

/** Sans SMTP configuré (dev) : le message est journalisé. */
class LoggingMailer : Mailer {
    private val log = LoggerFactory.getLogger(javaClass)
    override fun send(to: String, subject: String, body: String) {
        log.info("E-mail (non envoyé, SMTP absent) → {} : {}\n{}", to, subject, body)
    }
}
