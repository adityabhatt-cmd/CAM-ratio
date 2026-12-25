import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release key never lives in this public repo. Point CAMRATIO_SIGNING at a
// properties file with storeFile, storePassword, keyAlias and keyPassword.
val signingFile = System.getenv("CAMRATIO_SIGNING")?.let { file(it) }?.takeIf { it.exists() }
val signingProps = Properties().apply { signingFile?.inputStream()?.use { load(it) } }

android {
    namespace = "app.camratio"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "app.camratio"
        minSdk = 30
        targetSdk = 36
        versionCode = 2
        versionName = "2.0.0"
        // 64-bit and older 32-bit phones. The simulator needs -Psimulator.
        ndk { abiFilters += if (project.hasProperty("simulator")) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The simulator has no fast processor, so its build works out depth from a much smaller picture.
    defaultConfig.buildConfigField("int", "DEPTH_SIDE", if (project.hasProperty("simulator")) "126" else "0")

    signingConfigs {
        if (signingFile != null) create("release") {
            storeFile = signingFile.resolveSibling(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Smaller download: native code is packed in the APK and unpacked on install.
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("junit:junit:4.13.2")
}
