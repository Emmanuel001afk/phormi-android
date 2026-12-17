plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.uong.phormi"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.uong.phormi"
        minSdk = 26
        missingDimensionStrategy("implementation", "skeleton")
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = providers.environmentVariable("PHORMI_VERSION_CODE").orNull?.toIntOrNull() ?: 1
        versionName = providers.environmentVariable("PHORMI_VERSION_NAME").orNull ?: "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    buildFeatures { aidl = true }

    packaging { jniLibs { useLegacyPackaging = true } }

    lint {
        disable += "UnsafeOptInUsageError"
    }
}

dependencies {
    implementation(project(":embedded-openvpn"))
    testImplementation("junit:junit:4.13.2")
    // The disposable-email policy parses JSON, and 33 main sources already use org.json - but on a
    // plain JVM unit test the android.jar copy is a stub that throws "not mocked". This puts a real
    // implementation on the *test* classpath only; the APK still uses the platform's.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-process:2.8.4")
    implementation("androidx.webkit:webkit:1.17.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
}
