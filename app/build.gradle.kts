plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.complexityai.trhash"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.complexityai.trhash"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signé avec la clé debug pour pouvoir installer l'APK release directement.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Le modèle (.onnx) et le tokenizer ne doivent pas être compressés dans l'APK.
    androidResources { noCompress += listOf("onnx", "json") }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Package complet : inclut les opérateurs com.microsoft (MatMulNBits) utilisés par le q4f16.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
