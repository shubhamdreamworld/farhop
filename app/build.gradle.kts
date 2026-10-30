import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.farhop"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.farhop"
        // Android 10+ gives us the software Opus encoder in MediaCodec and modern
        // Bluetooth/Wi-Fi permission handling. Older phones are out of scope for now.
        minSdk = 29
        targetSdk = 36
        versionCode = 8
        versionName = "0.4.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing: keystore/farhop-release.jks + keystore.properties live only on
    // this machine (both git-ignored). Losing them means future updates cannot
    // install over the old app, so they are backed up like a password.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Phones are ARM; the emulator (x86_64) uses debug builds. Halves the download with MapLibre on board.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // Keep debug builds readable; logging is still redacted (see Log.kt).
            applicationIdSuffix = ".debug"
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
    sourceSets {
        // The frozen Room schemas, so MigrationTest can open old versions and replay the chain.
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

// Google's "Firelog" usage-reporting transport, which ML Kit (Gemini Nano) pulls in, is kept out
// of every configuration. The classes ML Kit resolves at start-up are provided as no-ops in
// src/main/java/com/google/android/datatransport (see TransportRuntime.java and TransportStubTest).
configurations.all {
    exclude(group = "com.google.android.datatransport")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    // Latest emoji font bundled, so every emoji renders the same on every phone, offline.
    implementation(libs.androidx.emoji2.bundled)
    // Offline vector maps from .mbtiles packs the user imports; the app never downloads tiles.
    implementation(libs.maplibre.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.cbor)

    implementation(libs.play.services.nearby)
    // QR codes are drawn and read on the phone: ZXing core for both, CameraX for the viewfinder.
    // (Google's play-services-code-scanner was dropped: it carried the Firelog usage transport.)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.sqlcipher.android)
    // On-device AI (Gemini Nano via Android AICore) where the phone has it; see app.farhop.ai.
    implementation(libs.mlkit.genai.prompt)
    // Tier B: a model downloaded into Farhop, for phones without Gemini Nano (Settings → AI).
    implementation(libs.mediapipe.genai)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
