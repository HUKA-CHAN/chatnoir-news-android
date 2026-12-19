plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "to.chatnoir.news"
    compileSdk = 34
    ndkVersion = "27.2.12479018"

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/cpp/Android.mk")
        }
    }

    defaultConfig {
        applicationId = "to.chatnoir.news"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        ndk {
            // ラジオ統合（LiteRT-LM）のネイティブライブラリ容量削減のため arm64 のみ
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("fixedDebug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // CIでもローカルでも同じ固定デバッグ鍵で署名し、上書きインストール可能にする
            signingConfig = signingConfigs.getByName("fixedDebug")
        }
        release {
            isMinifyEnabled = false
        }
    }
    packaging {
        jniLibs {
            // ネイティブライブラリを圧縮してAPKサイズを抑える
            useLegacyPackaging = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    // 記事本文の抽出・og:image の取得
    implementation("org.jsoup:jsoup:1.18.1")
    // フィルタ付きDNS (DNS over HTTPS) 経由のHTTPクライアント
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    // AIお好みパーソナルラジオ統合: 台本生成のローカルLLMとコルーチン
    // （edge-tts 合成は既存の okhttp を共用）
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
}
