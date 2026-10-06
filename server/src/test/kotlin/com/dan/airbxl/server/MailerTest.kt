package com.dan.airbxl.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class MailerTest {
    @Test
    fun `sans SMTP le lien de reinitialisation et l'adresse n'apparaissent jamais dans les logs`() {
        val logger = LoggerFactory.getLogger(LoggingMailer::class.java) as Logger
        val captured = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(captured)
        try {
            LoggingMailer().send("dan@example.be", "Réinitialisation", "Lien : https://airbxl.test/#reset=SECRET-TOKEN")
        } finally {
            logger.detachAppender(captured)
        }
        val line = captured.list.single().formattedMessage
        assertFalse("SECRET-TOKEN" in line, line)
        assertFalse("dan@example.be" in line, line)
        assertEquals("d***@example.be", maskEmail("dan@example.be"))
    }
}
