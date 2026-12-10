import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Чистый Kotlin/JVM-модуль (≈ class library без зависимостей от Android):
// тесты гоняются обычным JUnit на ПК, без эмулятора.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // Тест на реальных списках берёт их отсюда (их скачивает задача :app:downloadFilters).
    systemProperty("filtersDir", rootProject.file("app/src/main/assets/filters").absolutePath)
    testLogging {
        showStandardStreams = true
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
