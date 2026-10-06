package com.dan.airbxl.server

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class Credentials(val email: String, val password: String)
data class RefreshRequest(val refreshToken: String)
data class ResetRequest(val email: String)
data class ResetConfirm(val token: String, val newPassword: String)

@RestController
@RequestMapping("/auth")
class AuthController(private val auth: AuthService) {

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    fun register(@RequestBody c: Credentials, req: HttpServletRequest): TokenPair = auth.register(c.email, c.password, clientIp(req))

    @PostMapping("/login")
    fun login(@RequestBody c: Credentials, req: HttpServletRequest): TokenPair = auth.login(c.email, c.password, clientIp(req))

    @PostMapping("/refresh")
    fun refresh(@RequestBody r: RefreshRequest, req: HttpServletRequest): TokenPair = auth.refresh(r.refreshToken, clientIp(req))

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(@RequestBody r: RefreshRequest) = auth.logout(r.refreshToken)

    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun requestReset(@RequestBody r: ResetRequest, @RequestHeader("Accept-Language", required = false) lang: String?, req: HttpServletRequest) =
        auth.requestPasswordReset(r.email, requestLang(lang), clientIp(req))

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirmReset(@RequestBody r: ResetConfirm) = auth.resetPassword(r.token, r.newPassword)
}
