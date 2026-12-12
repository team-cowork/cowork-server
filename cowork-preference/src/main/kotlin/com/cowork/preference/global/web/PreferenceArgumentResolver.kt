package com.cowork.preference.global.web

import com.cowork.preference.domain.webhook.presentation.data.request.UpdateWebhookRequest
import com.cowork.preference.global.security.RequesterContext
import io.vaxcer.core.Component
import io.vaxcer.web.annotation.RequestBody
import io.vaxcer.web.error.BindingException
import io.vaxcer.web.mvc.ArgumentBinder
import io.vaxcer.web.mvc.ArgumentResolver
import io.vaxcer.web.mvc.MethodParameter
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode

@Component
class PreferenceArgumentResolver(private val jsonMapper: JsonMapper) : ArgumentResolver {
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

        if (parameter.isNullable && parameter.annotation<RequestBody>() != null &&
            (type == ObjectNode::class || type == UpdateWebhookRequest::class)
        ) {
            return ArgumentBinder { request ->
                try {
                    jsonMapper.readValue(request.bodyAsText(), type.java)
                } catch (_: JacksonException) {
                    null
                }
            }
        }
        return null
    }
}
