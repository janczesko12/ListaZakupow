plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("com.google.gms.google-services")
}

android {
    namespace = "com.example.listazakupow"

    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "pl.listazakupow.mobile"

        minSdk = 24
        targetSdk = 36

        val githubRunNumber =
            System.getenv("GITHUB_RUN_NUMBER")
                ?.toIntOrNull()
                ?: 30

        // Rezerwujemy zakres powyżej wcześniejszych lokalnych/publicznych kompilacji,
        // aby APK testowe można było instalować jako aktualizację.
        versionCode = 1000 + githubRunNumber

        val buildChannel = System.getenv("APP_BUILD_CHANNEL") ?: "local"
        versionName =
            if (buildChannel == "test") {
                "TEST-$githubRunNumber"
            } else {
                "v$githubRunNumber"
            }

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {

            storeFile =
                rootProject.file(
                    "listazakupow-release-new.jks"
                )

            storePassword =
                System.getenv("KEYSTORE_PASSWORD")

            keyAlias =
                System.getenv("KEY_ALIAS")

            keyPassword =
                System.getenv("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false

            signingConfig =
                signingConfigs.getByName("release")

            proguardFiles(
                getDefaultProguardFile(
                    "proguard-android-optimize.txt"
                ),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {

    // Firebase
    implementation(
        platform(
            libs.firebase.bom
        )
    )

    implementation(
        libs.firebase.auth
    )

    implementation(
        libs.firebase.firestore
    )

    implementation("com.google.firebase:firebase-storage")

    // Coil
    implementation(
        libs.coil.compose
    )

    // On-device OCR: rozpoznawanie nazw produktów po przytrzymaniu strony gazetki.
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // Jetpack Compose
    implementation(
        platform(libs.androidx.compose.bom)
    )

    implementation(
        libs.androidx.activity.compose
    )

    implementation(
        libs.androidx.compose.material3
    )

    implementation(
        libs.androidx.compose.ui
    )

    implementation(
        libs.androidx.compose.ui.graphics
    )

    implementation(
        libs.androidx.compose.ui.tooling.preview
    )

    // AndroidX
    implementation(
        libs.androidx.core.ktx
    )

    implementation(
        libs.androidx.lifecycle.runtime.ktx
    )

    implementation(
        libs.androidx.fragment.ktx
    )

    // Tests
    testImplementation(
        libs.junit
    )

    androidTestImplementation(
        platform(libs.androidx.compose.bom)
    )

    androidTestImplementation(
        libs.androidx.compose.ui.test.junit4
    )

    androidTestImplementation(
        libs.androidx.espresso.core
    )

    androidTestImplementation(
        libs.androidx.junit
    )

    // Debug
    debugImplementation(
        libs.androidx.compose.ui.test.manifest
    )

    debugImplementation(
        libs.androidx.compose.ui.tooling
    )
}
