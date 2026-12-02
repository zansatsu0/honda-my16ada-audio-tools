pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "honda-my16ada-audio-tools"

include(":xposed-stubs")
include(":honda-dsp-studio")
include(":car-bt-stereo-router")
include(":headunit-diag")
