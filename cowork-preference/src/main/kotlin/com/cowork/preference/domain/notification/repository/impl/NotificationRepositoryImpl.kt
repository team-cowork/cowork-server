package com.cowork.preference.domain.notification.repository.impl

import com.cowork.preference.domain.notification.model.ChannelNotificationPreference
import com.cowork.preference.domain.notification.model.ChannelNotificationSettings
import com.cowork.preference.domain.notification.repository.NotificationRepository
import com.cowork.preference.global.json.readJsonObject
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.serialization.json.JsonObject
import org.vaxcer.core.Repository
import org.vaxcer.data.DatabaseClient

@Repository
internal class NotificationRepositoryImpl(private val databaseClient: DatabaseClient) : NotificationRepository {

    private val preferences = databaseClient.table(
        "account_channel_notification",
        primaryKey = listOf(ChannelNotificationPreference::accountId, ChannelNotificationPreference::channelId),
    ) {
        json(
            ChannelNotificationPreference::settings,
            { it.toJson().toString() },
            { ChannelNotificationSettings.fromStored(readJsonObject(it)) },
        )
    }

    override suspend fun findByAccountIdAndChannelId(accountId: Long, channelId: Long): ChannelNotificationPreference? =
        preferences.find {
            where(ChannelNotificationPreference::accountId, accountId)
            where(ChannelNotificationPreference::channelId, channelId)
        }.singleOrNull()

    override suspend fun save(
        accountId: Long,
        channelId: Long,
        settings: ChannelNotificationSettings,
    ): ChannelNotificationPreference =
        preferences.upsertReturning(update = listOf(ChannelNotificationPreference::settings)) {
            set(ChannelNotificationPreference::accountId, accountId)
            set(ChannelNotificationPreference::channelId, channelId)
            set(ChannelNotificationPreference::settings, settings)
        }

    override suspend fun findPageForShare(
        afterAccountId: Long,
        afterChannelId: Long,
        limit: Int,
    ): List<ChannelNotificationPreference> = databaseClient.sql(
        """
            SELECT account_id, channel_id, settings, state_occurred_at
            FROM account_channel_notification
            WHERE (account_id, channel_id) > (:afterAccountId, :afterChannelId)
            ORDER BY account_id, channel_id
            LIMIT :limit
            FOR SHARE
        """.trimIndent(),
    ).bind("afterAccountId", afterAccountId).bind("afterChannelId", afterChannelId).bind("limit", limit)
        .map(preferences.rowMapper).list()
}
