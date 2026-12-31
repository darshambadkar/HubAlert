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
        versionCode = 7
        versionName = "1.4.2"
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

    buildFeatures {
        viewBinding = false
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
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

dependencies {
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.4.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
}
