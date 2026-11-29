plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.rdskillslab.ocr"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rdskillslab.ocr"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "1.5.1"

        // Ship arm64 native libs only; all model weights are bundled in assets/models.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    androidResources {
        noCompress += listOf("onnx")
    }

    // Stable signing: when CI (or a local build) supplies the persistent keystore via Gradle
    // properties, sign BOTH debug and release with it so every build is a clean upgrade and the
    // Play Store upload key is consistent. Without the properties, fall back to the default
    // debug key so ordinary local builds still work.
    signingConfigs {
        create("stable") {
            val sf = providers.gradleProperty("ocrStoreFile").orNull
            if (sf != null && file(sf).exists()) {
                storeFile = file(sf)
                storePassword = providers.gradleProperty("ocrStorePassword").orNull
                keyAlias = providers.gradleProperty("ocrKeyAlias").orNull
                keyPassword = providers.gradleProperty("ocrKeyPassword").orNull
            }
        }
    }

    buildTypes {
        debug {
            val stable = signingConfigs.getByName("stable")
            if (stable.storeFile != null) {
                signingConfig = stable
            }
        }
        release {
            isMinifyEnabled = false
            val stable = signingConfigs.getByName("stable")
            if (stable.storeFile != null) {
                signingConfig = stable
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Native ONNX Runtime for Android (CPU / XNNPACK)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.21.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
}
