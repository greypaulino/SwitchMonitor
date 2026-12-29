plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.greypaulino.switchmonitor"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.greypaulino.switchmonitor"
        minSdk = 23          // Android 6.0
        targetSdk = 37
        versionCode = 6
        versionName = "2.2.1"

        // The person detector is native code: only the two processors real phones and tablets use.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                // Every package that uses the Kotlin library is optimized with it: optimizing (renaming) kotlin.** while
                // OkHttp stayed as it was made the release build crash at start (IllegalAccessError in okhttp3.internal.Util).
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**", "okhttp3.**", "okio.**", "com.greypaulino.**", "com.google.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packaging { jniLibs { useLegacyPackaging = true } }   // compressed in the APK: it is sent around to update
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.okhttp)
    // Apache 2.0; the person detector of Presence. The model ships in the app, so nothing that downloads models from Play is needed
    // (it brought WorkManager, which the release build broke at start).
    implementation("com.google.mediapipe:tasks-vision:1.5.0") { exclude(group = "com.google.android.play") }
    // What MediaPipe brings, raised past published denial-of-service advisories.
    constraints {
        implementation("com.google.guava:guava:33.7.2-android")
        implementation("com.google.protobuf:protobuf-javalite:4.27.5")
    }
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
