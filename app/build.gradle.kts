import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.webkit)
    testImplementation(libs.junit)
}
