plugins {
    id("com.android.application")
}

android {
    namespace = "com.deeptutor.mobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.deeptutor.mobile"
        minSdk = 29          // Android 10+：避开旧版存储权限分支，WebView 也更稳定
        targetSdk = 34
        versionCode = 24
        versionName = "1.4.0"
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("keystore/deeptutor-release.jks")
            storePassword = System.getenv("DEEPTUTOR_KEYSTORE_PASS") ?: "deeptutor-mobile"
            keyAlias = "deeptutor"
            keyPassword = System.getenv("DEEPTUTOR_KEYSTORE_PASS") ?: "deeptutor-mobile"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    lint {
        abortOnError = false
    }
}

// 零第三方依赖：只用 Android 框架 API，没有 AndroidX / Kotlin / 网络库。
dependencies {
}
