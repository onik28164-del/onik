plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.neha.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.neha.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "2.1"
        buildConfigField("long", "BUILD_TIME", "${System.currentTimeMillis()}L")
    }

    buildFeatures { buildConfig = true }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    signingConfigs {
        create("neha") {
            storeFile = rootProject.file("neha.jks")
            storePassword = "nehapass2026"
            keyAlias = "neha"
            keyPassword = "nehapass2026"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("neha")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
