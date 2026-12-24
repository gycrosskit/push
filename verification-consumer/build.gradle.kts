plugins {
    kotlin("multiplatform") version "2.2.21-1.0.0"
    id("com.android.library") version "8.10.1"
}

val pushVersion = providers.gradleProperty("pushVersion").orElse("0.1.0").get()
val pushArtifact = "com.github.gycrosskit.push:push-core:$pushVersion"

kotlin {
    androidTarget { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) }
    iosArm64()
    iosX64()
    iosSimulatorArm64 {
        binaries.framework {
            baseName = "PushConsumer"
            isStatic = true
            export(pushArtifact)
        }
    }
    ohosArm64()
    sourceSets {
        commonMain.dependencies { api(pushArtifact) }
        androidMain.dependencies { implementation("cn.jiguang.sdk:jverification:3.4.8") }
    }
}

android {
    namespace = "io.github.gycrosskit.push.consumer"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// compile classpath 不包含库的 implementation 依赖。另查实际消费侧的运行时图。
val verifyPushRuntime by tasks.registering {
    doLast {
        val modules = configurations.getByName("debugRuntimeClasspath").resolvedConfiguration.resolvedArtifacts
            .map { it.moduleVersion.id }.filter { it.group == "cn.jiguang.sdk" }
        for ((name, version) in mapOf("jcore" to "5.6.0", "jpush" to "6.3.1", "jverification" to "3.4.8")) {
            val actual = modules.filter { it.name == name }
            check(actual.singleOrNull()?.version == version) { "Expected $name:$version, resolved $actual" }
            logger.lifecycle("Push consumer resolved ${actual.single()}")
        }
    }
}
tasks.matching { it.name == "compileDebugKotlinAndroid" }.configureEach { dependsOn(verifyPushRuntime) }
