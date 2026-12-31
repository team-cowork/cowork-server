package com.cowork.preference.global.config

import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.data.redis.Redis
import org.vaxcer.data.redis.RedisOperations
import org.vaxcer.data.redis.RedisProperties
import kotlin.time.Duration

internal fun VaxelContainer.registerSettingsCache() {
    if (environment["vaxcer.data.redis.url"] != null) return

    // Only the framework-managed Redis connection registers a required health check. (Codex, 2026-12-12T11:51:24Z)
    val defaults = RedisProperties(url = environment.require("cache.url"))
    val properties = defaults.copy(
        timeout = environment.property<Duration>("vaxcer.data.redis.timeout") ?: defaults.timeout,
        clientName = environment["vaxcer.data.redis.client-name"],
    )
    val failFast = environment.property<Boolean>("vaxcer.data.redis.fail-fast") ?: false
    register(VaxelDefinition("settingsCacheRedis", Redis::class) { Redis(properties, failFast) })
    register(VaxelDefinition("settingsCacheRedisOperations", RedisOperations::class) { RedisOperations(get<Redis>()) })
}
