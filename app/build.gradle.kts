import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

/** Phones need arm64-v8a. An emulator on a PC needs -Pabi=x86_64. */
val abi = providers.gradleProperty("abi").getOrElse("arm64-v8a")

/**
 * The parts of the engine that do the computing: one for every generation of processors, and one for
 * the graphics processor. The app opens the one that fits while it runs. Nothing is linked to them, so
 * they only get into the APK because they are named here; without them no model can be loaded.
 */
val plugins = if (abi == "arm64-v8a") {
    listOf("armv8.0_1", "armv8.2_1", "armv8.2_2", "armv8.6_1", "armv9.0_1", "armv9.2_1", "armv9.2_2").map { "ggml-cpu-android_$it" } + "ggml-opencl"
} else {
    listOf("ggml-cpu")
}

android {
    namespace = "com.whisperlm.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.mneme.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "2.8.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk { abiFilters += abi }
        externalNativeBuild {
            cmake {
                targets += plugins + "mneme"
                // Always optimised, also in debug builds: an unoptimised model is 20 times slower.
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared")
                if (providers.environmentVariable("USE_CCACHE").isPresent) {
                    arguments += listOf("-DCMAKE_C_COMPILER_LAUNCHER=ccache", "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache")
                }
            }
        }
    }

    signingConfigs {
        // Android only installs an update that is signed with the same key as the installed app.
        // This key is for installing builds by hand, on any computer; a store needs a private one.
        create("shared") {
            storeFile = rootProject.file("signing/mneme-sideload.keystore")
            storePassword = "android"
            keyAlias = "mneme"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("shared")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    androidResources {
        // ONNX Runtime and whisper read these files directly.
        noCompress += listOf("onnx", "bin")
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs {
            // The processor plugins are opened by path, so they have to exist as files.
            useLegacyPackaging = true
            // Only there to satisfy the linker; the real one belongs to the phone.
            excludes += "**/libOpenCL.so"
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // A test compares the guide with what the app says about its models.
        unitTests.all { it.inputs.file(rootProject.file("SETUP.md")).withPropertyName("guide").withPathSensitivity(PathSensitivity.NONE) }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        optIn.addAll(
            "androidx.compose.animation.ExperimentalSharedTransitionApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.ui.text.ExperimentalTextApi",
            "kotlinx.coroutines.ExperimentalCoroutinesApi",
            "kotlinx.coroutines.FlowPreview",
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.bundles.lifecycle)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.window)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.bundles.compose)

    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    implementation(libs.bundles.room)
    ksp(libs.room.compiler)

    implementation(libs.media3.exoplayer)
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.onnxruntime.jvm)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation(libs.compose.ui.test.manifest)
}
