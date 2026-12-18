plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Source is pinned as a Git submodule; native dependencies are pinned by upstream's submodules.
val upstream = rootProject.file("third_party/ics-openvpn/main/src")

android {
    namespace = "de.blinkt.openvpn"
    compileSdk = 36
    ndkVersion = "29.0.14206865"
    defaultConfig {
        minSdk = 26
        buildConfigField("boolean", "openvpn3", "false")
        externalNativeBuild { cmake {
            // NDK 29 supplies basename; avoid upstream compat declaration clashing with bionic.
            cFlags += "-DHAVE_BASENAME=1"
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        } }
    }
    buildFeatures { aidl = true; buildConfig = true }
    flavorDimensions += "implementation"
    productFlavors { create("skeleton") { dimension = "implementation" } }
    sourceSets {
        getByName("main") {
            java.srcDir(upstream.resolve("main/java"))
            aidl.srcDir(upstream.resolve("main/aidl"))
            res.srcDirs(upstream.resolve("main/res"), upstream.resolve("skeleton/res"))
            java.srcDir(upstream.resolve("skeleton/java"))
            assets.srcDir(upstream.resolve("main/assets"))
            assets.srcDir(rootProject.file("third_party/ics-openvpn/doc"))
        }
    }
    externalNativeBuild { cmake { path = upstream.resolve("main/cpp/CMakeLists.txt") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions {
        jvmTarget = "17"
        // Upstream uses Base64, experimental in this project's Kotlin 2.1 compiler.
        freeCompilerArgs += "-opt-in=kotlin.io.encoding.ExperimentalEncodingApi"
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.core:core-ktx:1.15.0")
}
