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

rootProject.name = "ClearTVBrowser"
include(":app")
// Этап 2: сюда добавится include(":adblock") — чистый Kotlin/JVM модуль с unit-тестами.
