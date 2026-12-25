import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
}

abstract class GenerateOtaSecretsTask : DefaultTask() {
    @get:Input
    abstract val otaToken: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val outFile = outputDir.get().asFile
            .resolve("io/github/zansatsu0/headunitdiag/OtaSecrets.java")
        outFile.parentFile.mkdirs()
        val escaped = otaToken.get()
            .trim()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "")
            .replace("\r", "")
        outFile.writeText(
            """
            package io.github.zansatsu0.headunitdiag;

            /**
             * Build-time injected shared OTA bearer secret.
             * Empty by default when MY16ADA_OTA_TOKEN is unset, which safely keeps
             * POST /api/ota/install disabled until configured by the user.
             */
            final class OtaSecrets {
                private OtaSecrets() {}
                static final String OTA_TOKEN = "$escaped";
            }
            """.trimIndent() + "\n"
        )
    }
}

val releaseKeystorePath: String? = System.getenv("SIGNING_KEYSTORE_PATH")
val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() && file(releaseKeystorePath).exists()
val otaTokenEnv: String = (System.getenv("MY16ADA_OTA_TOKEN") ?: "").trim()

android {
    namespace = "io.github.zansatsu0.headunitdiag"
    compileSdk = 34
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.zansatsu0.headunitdiag"
        minSdk = 17
        targetSdk = 33
        versionCode = 10
        versionName = "2.3.2"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = System.getenv("SIGNING_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: ""
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    lint {
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
        abortOnError = false
    }
}

androidComponents {
    onVariants { variant ->
        val capName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val taskProvider = tasks.register<GenerateOtaSecretsTask>("generateOtaSecrets$capName") {
            otaToken.set(otaTokenEnv)
        }
        variant.sources.java?.addGeneratedSourceDirectory(
            taskProvider,
            GenerateOtaSecretsTask::outputDir
        )
    }
}

configurations.configureEach {
    // Pure Java module targeting Android 4.2.2 (API 17): omit auto-added Kotlin stdlib.
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}
