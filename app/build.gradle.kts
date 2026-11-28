plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ru.ymuncensored"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.ymuncensored"
        minSdk = 23
        targetSdk = 35
        manifestPlaceholders["YANDEX_CLIENT_ID"] = "5cab0c3669be496e8f923a71e55dec5a"
        manifestPlaceholders["YANDEX_OAUTH_HOST"] = "oauth.yandex.ru"
        versionCode = 4
        versionName = "0.4.0"
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.yandex.android:authsdk:3.1.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
