plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "id.sentika.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "id.sentika.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 10101
        versionName = "1.1.1"
        vectorDrawables { useSupportLibrary = true }
        // Native sherpa-onnx hanya untuk ABI HP nyata; x86 dibuang supaya
        // APK tidak meledak. armeabi-v7a dipertahankan untuk HP 32-bit.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("RELEASE_KEYSTORE")
            if (keystorePath != null && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug { applicationIdSuffix = ".debug" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // TikTokLiveJava memakai API Java 16 (List.of, Stream.toList, dll).
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
    applicationVariants.all {
        val variant = this
        outputs.all {
            val output = this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl
            if (output != null) {
                val vName = variant.versionName ?: "0.0.0"
                output.outputFileName = if (variant.buildType.name == "release") {
                    "Sentika-v$vName.apk"
                } else {
                    "Sentika-v$vName-${variant.buildType.name}.apk"
                }
            }
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    // Diunduh + diverifikasi checksum + di-patch saat CI (lihat workflow):
    // sherpa-onnx AAR, model Piper di assets, jar TikTokLiveJava.
    implementation(files("libs/sherpa-onnx.aar"))
    implementation(files("libs/tiktok-api-patched.jar"))
    implementation(files("libs/tiktok-client-patched.jar"))
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("com.google.protobuf:protobuf-java:4.26.1")
    implementation("org.java-websocket:Java-WebSocket:1.5.5")
    // DI runtime yang dipakai TikTokLiveJava saat build() (bukan hanya build-time).
    implementation("com.github.jwdeveloper.DepenDance:DepenDance-Full:0.0.18-Release")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
