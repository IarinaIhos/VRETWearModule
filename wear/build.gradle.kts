plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.iarinaihos.vret"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.iarinaihos.vret"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        // Synthetic signals instead of the Samsung sensors, which do not exist on any
        // emulator image. Real Data Layer transport to the phone is unaffected.
        // Enable with: gradlew :wear:installDebug -PfakeSensors=true
        buildConfigField(
            "boolean",
            "USE_FAKE_SENSORS",
            (project.findProperty("fakeSensors") == "true").toString()
        )

        // Additionally skips the phone entirely and logs what would have been sent, for
        // driving the flow on a single unpaired emulator.
        // Enable with: gradlew :wear:installDebug -PfakeSensors=true -PloopbackChannel=true
        buildConfigField(
            "boolean",
            "USE_LOOPBACK_CHANNEL",
            (project.findProperty("loopbackChannel") == "true").toString()
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    useLibrary("wear-sdk")
    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // SessionRepositoryImpl logs via android.util.Log, which throws in plain JVM tests.
        unitTests.isReturnDefaultValues = true
    }
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs(setOf("libs"))
        }
    }
}

dependencies {
    implementation(libs.play.services.wearable)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    // Wear Material (not Material3) is what the watch UI uses; the unused Material3, Wear
    // Foundation and the preview/tooling artifacts were adding megabytes of dex to every
    // build, and each watch install goes over wireless ADB where size is the dominant cost.
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    implementation(libs.kotlinx.coroutines.play.services)
    // Provides the Android Dispatchers.Main implementation that viewModelScope requires.
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation("androidx.wear.compose:compose-material:1.4.1")
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}