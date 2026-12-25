import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    id("com.android.application")
}

abstract class BuildMfiI2cHelperTask : DefaultTask() {
    @get:InputFile
    abstract val helperScript: RegularFileProperty

    @get:InputFile
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val execOps: ExecOperations

    @TaskAction
    fun buildHelper() {
        val outDir = outputDir.get().asFile
        outDir.mkdirs()
        val outElf = outDir.resolve("mfi_i2c_helper")
        val objFile = temporaryDir.resolve("mfi_i2c_helper.o")
        execOps.exec {
            commandLine(
                "python3",
                helperScript.get().asFile.absolutePath,
                sourceFile.get().asFile.absolutePath,
                outElf.absolutePath,
                objFile.absolutePath
            )
        }
    }
}

val releaseKeystorePath: String? = System.getenv("SIGNING_KEYSTORE_PATH")
val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() && file(releaseKeystorePath).exists()

android {
    namespace = "io.github.zansatsu0.carplay"
    compileSdk = 34
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.zansatsu0.carplay"
        minSdk = 17
        targetSdk = 22
        versionCode = 2
        versionName = "0.2.0"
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
        val taskProvider = tasks.register<BuildMfiI2cHelperTask>("buildMfiI2cHelper$capName") {
            helperScript.set(rootProject.layout.projectDirectory.file("tools/build_armv7_static.py"))
            sourceFile.set(layout.projectDirectory.file("src/main/jni/mfi_i2c_helper.c"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            taskProvider,
            BuildMfiI2cHelperTask::outputDir
        )
    }
}

configurations.configureEach {
    // Pure Java module targeting Android 4.2.2 (API 17): omit auto-added Kotlin stdlib.
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}
