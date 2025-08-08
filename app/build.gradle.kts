// In WallpaperChanger/app/build.gradle.kts

plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.example.wallpaperchanger"
    compileSdk = 34 // Ensure this is 34

    defaultConfig {
        applicationId = "com.example.wallpaperchanger"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        viewBinding = true // You had this
        compose = true     // Essential for Compose
    }

    composeOptions {
        // For Kotlin 1.9.22 and Compose BOM 2024.06.00 (which uses Compose UI 1.6.x)
        // 1.5.11 is the recommended version.
        kotlinCompilerExtensionVersion = "1.5.10"
    }

    packaging { // You had this, keep it
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/{LGPL2.1,LICENSE.txt}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }

    compileOptions { // Ensure these are set for broader compatibility
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    // Jetpack Compose - Use the Bill of Materials (BOM)
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00") // Use the latest stable BOM
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Individual Compose libraries (versions managed by BOM)
    implementation("androidx.compose.runtime:runtime") // Explicitly add runtime
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.documentfile:documentfile:1.0.1") // For DocumentFile

    // Your other existing core dependencies
    implementation("androidx.core:core-ktx:1.12.0") // Or your latest stable
    implementation("androidx.appcompat:appcompat:1.7.1") // Or your latest stable
    implementation("com.google.android.material:material:1.12.0") // Or your latest stable
    implementation("androidx.constraintlayout:constraintlayout:2.2.1") // If activity_main.xml uses it

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3") // Or latest stable

    // OkHttp
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // WorkManager
    implementation("androidx.work:work-runtime-ktx:2.9.0")
}
