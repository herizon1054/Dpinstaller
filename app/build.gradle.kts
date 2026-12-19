plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "tw.c4tools.installer"
    compileSdk = 35

    defaultConfig {
        applicationId = "tw.c4tools.installer"
        // 26：用到 java.util.Base64（Android 8.0 以上）
        minSdk = 26
        targetSdk = 35
        versionCode = 31
        versionName = "0.31"
    }

    buildTypes {
        release {
            // v0.21（Merlin 要求加混淆）：R8 縮減＋混淆，規則見 proguard-rules.pro。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// 沒有任何第三方依賴：只用 Android SDK 與 Kotlin 標準函式庫
