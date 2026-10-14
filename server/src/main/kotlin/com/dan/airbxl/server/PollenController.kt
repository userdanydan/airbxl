package com.dan.airbxl.server

import com.dan.airbxl.data.PollenMeasurements
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.TimeUnit

/**
 * GET /pollen — comptages de pollens et de moisissures de Sciensano (station de Bruxelles), publics : ce sont
 * des données publiques, sans rien de personnel, lues par l'appli avec ou sans compte.
 * 503 tant qu'aucune récolte n'a réussi (l'appli continue alors avec la seule prévision Copernicus).
 */
@RestController
class PollenController(private val pollen: PollenService) {

    @GetMapping("/pollen")
    fun pollen(): ResponseEntity<PollenMeasurements> {
        val m = pollen.current() ?: return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build()
        // 30 min de cache (navigateur, Cloudflare) : les chiffres ne changent qu'une fois par jour.
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.MINUTES).cachePublic()).body(m)
    }
}
