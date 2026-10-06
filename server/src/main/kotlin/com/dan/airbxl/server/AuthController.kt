package com.dan.airbxl.server

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** Corps JSON des requêtes d'inscription et de connexion. */
data class Credentials(val email: String, val password: String)
/** Corps JSON du rafraîchissement et de la déconnexion. */
data class RefreshRequest(val refreshToken: String)
/** Corps JSON de la demande « mot de passe oublié ». */
data class ResetRequest(val email: String)
/** Corps JSON du choix du nouveau mot de passe (jeton reçu par e-mail). */
data class ResetConfirm(val token: String, val newPassword: String)

/**
 * Routes publiques des comptes (`/auth/...`). Volontairement minces : elles lisent la requête, l'adresse IP
 * réelle (limites anti-abus) et la langue, puis délèguent tout à [AuthService], où sont les règles.
 */
@RestController
@RequestMapping("/auth")
class AuthController(private val auth: AuthService) {

    /** POST /auth/register — crée un compte et renvoie une session (201). */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    fun register(@RequestBody c: Credentials, req: HttpServletRequest): TokenPair = auth.register(c.email, c.password, clientIp(req))

    /** POST /auth/login — ouvre une session. */
    @PostMapping("/login")
    fun login(@RequestBody c: Credentials, req: HttpServletRequest): TokenPair = auth.login(c.email, c.password, clientIp(req))

    /** POST /auth/refresh — échange un jeton de rafraîchissement contre une nouvelle paire de jetons. */
    @PostMapping("/refresh")
    fun refresh(@RequestBody r: RefreshRequest, req: HttpServletRequest): TokenPair = auth.refresh(r.refreshToken, clientIp(req))

    /** POST /auth/logout — ferme la session (204). */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(@RequestBody r: RefreshRequest) = auth.logout(r.refreshToken)

    /** POST /auth/password-reset/request — envoie le lien de réinitialisation, dans la langue de l'appli (202, même si l'adresse est inconnue). */
    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun requestReset(@RequestBody r: ResetRequest, @RequestHeader("Accept-Language", required = false) lang: String?, req: HttpServletRequest) =
        auth.requestPasswordReset(r.email, requestLang(lang), clientIp(req))

    /** POST /auth/password-reset/confirm — nouveau mot de passe avec le jeton du lien (204). */
    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirmReset(@RequestBody r: ResetConfirm) = auth.resetPassword(r.token, r.newPassword)
}
