package com.dan.airbxl.server

import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.security.MessageDigest

/**
 * Route interne appelée par le Worker de cron (cron/worker.js), pas par les utilisateurs : protégée par un
 * secret partagé dans l'en-tête X-Cron-Secret, comparé en temps constant (`MessageDigest.isEqual`) pour
 * qu'on ne puisse pas le deviner caractère par caractère en mesurant les temps de réponse.
 */
@RestController
class JobsController(private val tickService: TickService, private val props: AirbxlProperties) {

    /** POST /jobs/tick — un passage du cron ; refuse (401) si le secret manque, est faux, ou n'est pas configuré. */
    @PostMapping("/jobs/tick")
    fun tick(@RequestHeader("X-Cron-Secret", required = false) secret: String?): TickReport {
        val expected = props.cronSecret
        val ok = expected.isNotBlank() && secret != null &&
            MessageDigest.isEqual(expected.toByteArray(), secret.toByteArray())
        if (!ok) throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        return tickService.tick()
    }
}
