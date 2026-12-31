plugins {
    application
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
}

group = "com.cowork"
version = "20261222.0"

repositories {
    mavenCentral()
}

application {
    mainClass = "com.cowork.preference.CoworkPreferenceApplicationKt"
}

kotlin {
    jvmToolchain(libs.versions.java.get().toInt())
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

ktlint {
    version.set(libs.versions.ktlint.asProvider())
    filter {
        val generated = layout.buildDirectory.dir("generated/ksp")
        exclude { it.file.startsWith(generated.get().asFile) }
    }
}

dependencies {
    implementation(libs.vaxcer) {
        exclude(group = "ch.qos.logback", module = "logback-classic")
    }
    implementation(libs.vaxcer.metrics)
    implementation(libs.vaxcer.data)
    implementation(libs.vaxcer.data.flyway)
    implementation(libs.vaxcer.data.kafka)
    implementation(libs.vaxcer.data.redis)
    ksp(libs.vaxcer.ksp)

    implementation(libs.hibernate.validator)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.micrometer.registry.prometheus)
    runtimeOnly(libs.log4j.slf4j2.impl)
    runtimeOnly(libs.log4j.core)
    runtimeOnly(libs.log4j.layout.template.json)
    runtimeOnly(libs.r2dbc.postgresql)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Xshare:off")
    systemProperty("net.bytebuddy.safe", "true")
    systemProperty("slf4j.internal.verbosity", "WARN")
}
