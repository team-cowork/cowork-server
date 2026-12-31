package com.cowork.preference.domain.access.effective.presentation.data.response

import com.cowork.preference.domain.access.effective.model.EffectivePermissionResult
import com.cowork.preference.domain.access.effective.model.PermissionScope
import com.cowork.preference.domain.access.permission.PermissionDecision
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class EffectivePermissionResponse(
    val accountId: Long,
    val scope: Scope,
    @Serializable(with = InstantTextSerializer::class) val evaluatedAt: Instant,
    val permissions: Map<String, Boolean>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val explanations: Map<String, PermissionDecision>? = null,
) {
    @Serializable(with = ScopeSerializer::class)
    sealed class Scope(val type: String) {
        data object Account : Scope("ACCOUNT")
        class Team(val teamId: Long) : Scope("TEAM")
        class Channel(val teamId: Long?, val channelId: Long, val archived: Boolean?) : Scope("CHANNEL")
        class Project(val teamId: Long?, val projectId: Long) : Scope("PROJECT")
    }

    companion object {
        fun from(result: EffectivePermissionResult) = EffectivePermissionResponse(
            accountId = result.accountId,
            scope = when (val scope = result.scope) {
                PermissionScope.Account -> Scope.Account
                is PermissionScope.Team -> Scope.Team(scope.teamId)
                is PermissionScope.Channel -> Scope.Channel(result.teamId, scope.channelId, result.channelArchived)
                is PermissionScope.Project -> Scope.Project(result.teamId, scope.projectId)
            },
            evaluatedAt = result.evaluatedAt,
            permissions = result.decisions.mapValues { it.value.allowed },
            explanations = result.decisions.takeIf { result.explain },
        )
    }
}

internal object InstantTextSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("java.time.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

// Generated sealed-class serialization writes `type` first and changes the documented schema. (Claude, 2026-12-31T03:59:11Z)
internal object ScopeSerializer : KSerializer<EffectivePermissionResponse.Scope> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor

    override fun serialize(encoder: Encoder, value: EffectivePermissionResponse.Scope) {
        val json = buildJsonObject {
            when (value) {
                EffectivePermissionResponse.Scope.Account -> Unit

                is EffectivePermissionResponse.Scope.Team -> put("teamId", value.teamId)

                is EffectivePermissionResponse.Scope.Channel -> {
                    put("teamId", value.teamId)
                    put("channelId", value.channelId)
                    put("archived", value.archived)
                }

                is EffectivePermissionResponse.Scope.Project -> {
                    put("teamId", value.teamId)
                    put("projectId", value.projectId)
                }
            }
            put("type", value.type)
        }
        (encoder as JsonEncoder).encodeJsonElement(json)
    }

    override fun deserialize(decoder: Decoder): EffectivePermissionResponse.Scope =
        throw SerializationException("Permission scopes are write-only")
}
