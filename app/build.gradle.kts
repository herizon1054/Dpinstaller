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

    // v0.31：正式版簽章。只在環境變數齊全時啟用（給 GitHub Actions 發佈機器人用）；
    // 本機或 Android Studio 沒設這些變數時不建 signingConfig，照舊用各自的簽章，不影響建置。
    val ksFile = System.getenv("KEYSTORE_FILE")
    val ksPass = System.getenv("KEYSTORE_PASSWORD")
    val keyAlias0 = System.getenv("KEY_ALIAS")
    val keyPass = System.getenv("KEY_PASSWORD")
    val hasReleaseSigning = ksFile != null && ksPass != null && keyAlias0 != null && keyPass != null
    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(ksFile!!)
                storePassword = ksPass
                keyAlias = keyAlias0
                keyPassword = keyPass
            }
        }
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
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
