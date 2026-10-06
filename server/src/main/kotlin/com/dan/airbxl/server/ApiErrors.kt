package com.dan.airbxl.server

import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException

/**
 * Erreur métier destinée à l'utilisateur : une CLÉ de traduction (i18n/messages_*.properties)
 * plutôt qu'un texte, traduite au dernier moment dans la langue de l'appli qui a fait la requête.
 * Hérite de ResponseStatusException pour garder la sémantique HTTP (et les noRollbackFor existants).
 */
class ApiError(status: HttpStatus, val key: String, vararg val args: Any?) : ResponseStatusException(status, key)

/**
 * Langue de la réponse d'après l'en-tête Accept-Language envoyé par l'appli (« nl », « en »,
 * ou celui d'un navigateur : « nl-BE,nl;q=0.9 »). Sans en-tête (anciens clients) : français.
 */
fun requestLang(acceptLanguage: String?): Lang =
    if (acceptLanguage.isNullOrBlank()) Lang.FR else Lang.fromSystem(acceptLanguage.substringBefore(',').trim())

/**
 * Traduit les [ApiError] au format RFC 9457 : {"status":409,"detail":"<texte dans la langue demandée>"}.
 * Priorité maximale : sinon le gestionnaire Problem Details de Spring, qui sait aussi traiter les
 * ResponseStatusException, passerait avant et renverrait la clé brute.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiErrorHandler {
    /** Transforme une [ApiError] en réponse HTTP avec un message dans la langue demandée. */
    @ExceptionHandler(ApiError::class)
    fun handle(e: ApiError, request: HttpServletRequest): ResponseEntity<ProblemDetail> {
        // (@RequestHeader n'est pas disponible dans un @ExceptionHandler : on lit la requête.)
        val detail = Tr(requestLang(request.getHeader("Accept-Language")))(e.key, *e.args)
        return ResponseEntity.status(e.statusCode).body(ProblemDetail.forStatusAndDetail(e.statusCode, detail))
    }
}
