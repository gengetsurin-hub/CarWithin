import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.android")
    alias(libs.plugins.kotlin.compose)
}

// 敏感参数（Wi-Fi、二维码 key/mac）放 ../secret.properties，不入库；缺失时为空
val secretFile = rootProject.file("../secret.properties")
val secretProps = Properties().apply {
    if (secretFile.exists()) secretFile.inputStream().use { load(it) }
}
fun secretValue(name: String): String =
    (secretProps.getProperty(name) ?: "").replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "com.example.carwithin"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.carwithin.kove"
        minSdk = 26
        targetSdk = 35
        versionCode = 24
        versionName = "1.4.2-kove.22"

        buildConfigField("String", "EYLINK_SSID", "\"${secretValue("ssid")}\"")
        buildConfigField("String", "EYLINK_PWD", "\"${secretValue("pwd")}\"")
        buildConfigField("String", "EYLINK_KEY", "\"${secretValue("key")}\"")
        buildConfigField("String", "EYLINK_MAC", "\"${secretValue("mac")}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("../keys/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.zxing:core:3.5.3")
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
