// 用 Android Studio / Gradle 构建时使用本文件。
// 注意：本仓库的“已验证构建路径”是根目录的 build-apk.ps1（不依赖 Gradle）。
// 这份 Gradle 配置只是为了让工程能直接用 Android Studio 打开，未在本次交付环境中构建验证。
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "DeepTutorMobile"
include(":app")
