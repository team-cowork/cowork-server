package com.cowork.preference.global.config

import io.r2dbc.spi.Option
import org.vaxcer.VaxcerBuilder
import org.vaxcer.core.env.EnvironmentLoader
import org.vaxcer.data.DatabaseProperties
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal fun VaxcerBuilder.bindDeploymentEnvironment() {
    val profiles = if (System.getenv("APP_CONFIG_PROFILE") == "prod") listOf("prod") else emptyList()
    if (profiles.isNotEmpty()) profiles(*profiles.toTypedArray())
    val overrides = buildMap {
        fun port(variable: String, property: String) {
            System.getenv(variable)?.toIntOrNull()?.let { put(property, it.toString()) }
        }
        fun nonBlank(variable: String, property: String) {
            System.getenv(variable)?.takeIf(String::isNotBlank)?.let { put(property, it) }
        }
        port("PORT", "vaxcer.server.port")
        port("DB_PORT", "postgres.port")
        port("REDIS_PORT", "cache.port")
        // These deployment aliases take precedence over both native environment variables and JVM properties. (Codex, 2026-12-11T17:12:26Z)
        nonBlank("DB_HOST", "postgres.host")
        nonBlank("DB_NAME", "postgres.database")
        nonBlank("DB_USERNAME", "vaxcer.data.datasource.username")
        nonBlank("DB_PASSWORD", "vaxcer.data.datasource.password")
        nonBlank("REDIS_HOST", "cache.host")
        nonBlank("KAFKA_BOOTSTRAP_SERVERS", "vaxcer.data.kafka.bootstrap-servers")
        System.getenv("DB_POOL_SIZE")?.takeIf(String::isNotBlank)?.let {
            put("vaxcer.data.datasource.pool.max-size", (it.toIntOrNull() ?: 5).toString())
        }
        System.getenv("DB_SCHEMA")?.takeIf(String::isNotBlank)?.let {
            put("postgres.schema", URLEncoder.encode(it, StandardCharsets.UTF_8))
        }
        kafkaClientProperties().forEach { (key, value) ->
            put("vaxcer.data.kafka.client-properties[$key]", value)
        }
    }
    overrides.forEach { (key, value) -> literalProperties(key to value) }
    val environment = EnvironmentLoader(overrides = overrides, profiles = profiles).load(overrides.keys)
    val datasource = environment.bind<DatabaseProperties>("vaxcer.data.datasource")
    require(!datasource.username.isNullOrBlank()) { "Provide the database username" }
    require(!datasource.password.isNullOrBlank()) { "Provide the database password" }

    // Vaxcer requires an explicit JDBC URL for PostgreSQL URLs with a schema query. (Codex, 2026-12-11T17:07:20Z)
    if (!environment.containsKey("vaxcer.data.flyway.jdbc-url") && '?' in datasource.url) {
        literalProperties("vaxcer.data.flyway.jdbc-url" to "jdbc:${datasource.url.substringAfter(':')}")
    }
    if (!environment.containsKey("vaxcer.data.flyway.default-schema")) {
        datasource.connectionOptions().getValue(Option.valueOf<String>("schema"))?.let {
            literalProperties("vaxcer.data.flyway.default-schema" to it)
        }
    }
}
