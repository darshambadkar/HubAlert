import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.darsh.hubalert"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.darsh.hubalert"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    // Sign with your own key in keystore/hubalert.jks (not in the repo) so updates install
    // over the old app. Without it, builds fall back to the standard debug key.
    val keyFile = rootProject.file("keystore/hubalert.jks")
    val shared = if (keyFile.exists()) {
        signingConfigs.create("shared") {
            storeFile = keyFile
            storePassword = (findProperty("HUBALERT_STORE_PASSWORD") as String?) ?: "hubalert"
            keyAlias = (findProperty("HUBALERT_KEY_ALIAS") as String?) ?: "hubalert"
            keyPassword = (findProperty("HUBALERT_KEY_PASSWORD") as String?) ?: "hubalert"
        }
    } else null

    buildTypes {
        debug {
            if (shared != null) signingConfig = shared
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = shared ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
