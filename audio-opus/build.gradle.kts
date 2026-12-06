plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ktlint)
}

val apmExperimentRoot = providers.gradleProperty("apmExperimentRoot").orNull
val opusSourceArchive = providers.gradleProperty("opusSourceArchive").orNull
val bluetoothStandardOutputExperiment = providers.gradleProperty("bluetoothStandardOutputExperiment").orNull?.toBooleanStrict() ?: false

val sdkRoot = System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME").orEmpty()
val hasCmake = sdkRoot.isNotEmpty() && file("$sdkRoot/cmake").isDirectory

android {
    namespace = "io.github.ts3mobile.audio.opus"
    compileSdk = 36
    if (hasCmake) {
        ndkVersion = "27.0.12077973"
    }

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("bool", "bluetooth_standard_output_experiment", bluetoothStandardOutputExperiment.toString())

        if (hasCmake) {
            externalNativeBuild {
                cmake {
                    cppFlags += "-std=c++17"
                    arguments += "-DANDROID_STL=c++_shared"
                    arguments += "-DTS3_APM_ROOT=${apmExperimentRoot.orEmpty()}"
                    arguments += "-DTS3_OPUS_ARCHIVE=${opusSourceArchive.orEmpty()}"
                }
            }
        }
        if (apmExperimentRoot != null) testInstrumentationRunnerArguments["apmExperiment"] = "true"
    }

    if (hasCmake) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencyLocking {
    lockMode.set(LockMode.LENIENT)
}

configurations.all {
    resolutionStrategy.activateDependencyLocking()
}

dependencies {
    implementation(project(":ts3-protocol"))

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
