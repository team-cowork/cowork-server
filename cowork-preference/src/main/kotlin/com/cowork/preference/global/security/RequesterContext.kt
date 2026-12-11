package com.cowork.preference.global.security

import io.vaxcer.web.http.HttpRequest

data class RequesterContext(val userId: Long) {
    companion object {
        fun from(request: HttpRequest): RequesterContext? = request.headers["X-User-Id"]
            ?.toLongOrNull()?.takeIf { it > 0 }?.let(::RequesterContext)
    }
}
