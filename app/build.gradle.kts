plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "org.opendwg.viewer"
    compileSdk = 35
    defaultConfig {
        applicationId = "org.opendwg.viewer"
        minSdk = 24
        targetSdk = 35
        versionCode = 3
        versionName = "0.3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    val keystore = System.getenv("KEYSTORE_FILE")
    if (keystore != null) signingConfigs.getByName("debug") {
        storeFile = file(keystore)
        storePassword = System.getenv("KEYSTORE_PASSWORD")
        keyAlias = "dwgviewer"
        keyPassword = System.getenv("KEYSTORE_PASSWORD")
    }
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
}
