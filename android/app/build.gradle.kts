plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "kr.eunjung.radio"
    compileSdk = 34
    defaultConfig {
        applicationId = "kr.eunjung.radio"
        minSdk = 24
        targetSdk = 34
        versionCode = 11
        versionName = "1.10"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // 고정 서명키: 매번 같은 서명이라 새 앱을 기존 앱 위에 덮어 설치할 수 있음
    signingConfigs {
        create("fixed") {
            storeFile = file("radio-debug.keystore")
            storePassword = "android"; keyAlias = "radio"; keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
    }
}
dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
}
