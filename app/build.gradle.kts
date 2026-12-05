plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.instinct.browser"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.instinct.assistant"
        minSdk = 29
        targetSdk = 35
        versionCode = 902
        versionName = "0.9.2-stablekey"
        ndk { abiFilters += listOf("armeabi-v7a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // One fixed signing key for every build (from CI secrets), so each release installs over the last one.
    // Without the secrets (a local build) it falls back to the normal debug key.
    val ksPath = System.getenv("INSTINCT_KEYSTORE_PATH")
    if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
        signingConfigs {
            create("stable") {
                storeFile = file(ksPath)
                storePassword = System.getenv("INSTINCT_KEYSTORE_PASSWORD")
                keyAlias = "instinct"
                keyPassword = System.getenv("INSTINCT_KEYSTORE_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
            }
        }
        buildTypes { getByName("debug") { signingConfig = signingConfigs.getByName("stable") } }
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

chaquopy {
    defaultConfig {
        version = "3.11"
        buildPython("python3")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.webkit:webkit:1.12.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
}
