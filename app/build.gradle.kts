import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val isPlayStore = (project.findProperty("playStore")?.toString()?.toBoolean() == true)

android {
    namespace = "com.sambhavjain.gallery"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.sambhavjain.gallery"
        minSdk = 29
        targetSdk = 36
        versionCode = 16
        versionName = "1.11"
        ndk { abiFilters += listOf("arm64-v8a") }
        buildConfigField("boolean", "IS_PLAY", isPlayStore.toString())
    }
    // same upload key as Face Orbit (needed for the signature-level permission link). Never print or commit it.
    val keys = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
    signingConfigs {
        create("upload") {
            if (keys.isNotEmpty()) {
                storeFile = rootProject.file(keys.getProperty("storeFile"))
                storePassword = keys.getProperty("storePassword")
                keyAlias = keys.getProperty("keyAlias")
                keyPassword = keys.getProperty("keyPassword")
            }
        }
    }
    sourceSets {
        if (isPlayStore) {
            getByName("release").manifest.srcFile("src/play/AndroidManifest.xml")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("upload")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += listOf("onnx") }
    packaging { resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/**", "/META-INF/*.version") }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation(project(":facecore"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("io.coil-kt:coil-compose:2.7.0")
    val media3 = "1.5.1"
    for (m in listOf("exoplayer", "ui", "transformer", "effect", "common"))
        implementation("androidx.media3:media3-$m:$media3")
    implementation("com.google.crypto.tink:tink-android:1.15.0")        // AES-GCM-HKDF streaming AEAD for vault files
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")             // Argon2id (vetted implementation)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
