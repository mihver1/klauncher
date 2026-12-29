plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.klauncher"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.klauncher"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "0.13.0"
    }

    // Keep all four native ABIs, but compress them to stay below the 64 MiB OTA limit.
    packaging.jniLibs.useLegacyPackaging = true

    // Same package and signing identity: either variant can update the previous launcher.
    flavorDimensions += "network"
    productFlavors {
        create("weather") {
            dimension = "network"
            buildConfigField("boolean", "WEATHER_ENABLED", "true")
        }
        create("offline") {
            dimension = "network"
            buildConfigField("boolean", "WEATHER_ENABLED", "false")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
}
