package com.cowork.preference.global.web

import com.cowork.preference.global.json.readJsonObject
import com.cowork.preference.global.security.RequesterContext
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Component
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.mvc.ArgumentBinder
import org.vaxcer.web.mvc.ArgumentResolver
import org.vaxcer.web.mvc.MethodParameter

@Component
class PreferenceArgumentResolver : ArgumentResolver {
    override fun binderFor(parameter: MethodParameter): ArgumentBinder? {
        val type = parameter.classifier ?: return null
        if (type == RequesterContext::class) {
            return ArgumentBinder { request ->
                val requester = RequesterContext.from(request)
                if (requester == null &&
                    !parameter.isNullable
                ) {
                    throw BindingException("Missing or invalid requester headers")
                }
                requester
            }
        }

        if (parameter.isNullable && parameter.annotation<RequestBody>() != null && type == JsonObject::class) {
            return ArgumentBinder { request ->
                try {
                    readJsonObject(request.bodyAsText())
                } catch (_: BindingException) {
                    null
                }
            }
        }
        return null
    }
}
