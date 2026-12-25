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

abstract class BuildArmv7HelperTask : DefaultTask() {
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
        val outElf = outDir.resolve("waa_ap0_ctl")
        val objFile = temporaryDir.resolve("waa_ap0_ctl.o")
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
    namespace = "io.github.zansatsu0.hondadsp"
    compileSdk = 34
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // Intentionally uses Honda Hack's built-in Xposed v54 module slot
        // so the module loads without modifying /system or /vendor.
        applicationId = "cn.autohack.coolui"
        minSdk = 17
        targetSdk = 22
        versionCode = 20
        versionName = "3.2.13"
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
        val taskProvider = tasks.register<BuildArmv7HelperTask>("buildWaaAp0Ctl$capName") {
            helperScript.set(rootProject.layout.projectDirectory.file("tools/build_armv7_static.py"))
            sourceFile.set(layout.projectDirectory.file("src/main/jni/waa_ap0_ctl.c"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            taskProvider,
            BuildArmv7HelperTask::outputDir
        )
    }
}

configurations.configureEach {
    // Pure Java module targeting Android 4.2.2 (API 17): omit auto-added Kotlin stdlib.
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}

dependencies {
    compileOnly(project(":xposed-stubs"))
}
