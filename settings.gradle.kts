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

rootProject.name = "BlueCom"

include(":app")
include(":core:protocol")
include(":core:transport")
include(":core:media")
include(":core:audio")
include(":core:security")
include(":core:session")
include(":transport:nearby")
include(":transport:wifidirect")
include(":transport:ble")
