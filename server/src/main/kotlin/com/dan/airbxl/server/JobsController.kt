package com.dan.airbxl.server

import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.security.MessageDigest

@RestController
class JobsController(private val tickService: TickService, private val props: AirbxlProperties) {

    @PostMapping("/jobs/tick")
    fun tick(@RequestHeader("X-Cron-Secret", required = false) secret: String?): TickReport {
        val expected = props.cronSecret
        val ok = expected.isNotBlank() && secret != null &&
            MessageDigest.isEqual(expected.toByteArray(), secret.toByteArray())
        if (!ok) throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        return tickService.tick()
    }
}
