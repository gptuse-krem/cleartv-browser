import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.cleartv.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cleartv.browser"
        minSdk = 29          // Android 10 — XGIMI MoGo Pro
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    // Общий debug-ключ в репозитории: APK из GitHub Actions и с вашего ПК подписаны одинаково,
    // поэтому новая версия ставится поверх старой без удаления. Это НЕ релизный ключ.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.jks")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":adblock"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.webkit)
    testImplementation(libs.junit)
}

// Списки фильтров скачиваются при сборке в assets (в git не хранятся).
// Если файл уже есть — повторно не качается; чтобы обновить, удалите папку app/src/main/assets/filters.
val filterLists = mapOf(
    "easylist.txt" to "https://easylist.to/easylist/easylist.txt",
    "ruadlist.txt" to "https://easylist-downloads.adblockplus.org/advblock.txt",
)
val filtersDir = layout.projectDirectory.dir("src/main/assets/filters").asFile

val downloadFilters by tasks.registering {
    group = "cleartv"
    description = "Скачивает EasyList и RuAdList в assets/filters"
    doLast {
        filtersDir.mkdirs()
        filterLists.forEach { (name, url) ->
            val target = File(filtersDir, name)
            if (target.exists() && target.length() > 0) return@forEach
            logger.lifecycle("Скачиваю $url")
            val tmp = File(filtersDir, "$name.part")
            URI(url).toURL().openStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
            check(tmp.length() > 10_000) { "Слишком маленький файл фильтров: $url" }
            tmp.renameTo(target)
        }
    }
}

tasks.named("preBuild") { dependsOn(downloadFilters) }
