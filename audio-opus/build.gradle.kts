plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ktlint)
}

val apmExperimentRoot = providers.gradleProperty("apmExperimentRoot").orNull
val opusSourceArchive = providers.gradleProperty("opusSourceArchive").orNull
val bluetoothStandardOutputExperiment = providers.gradleProperty("bluetoothStandardOutputExperiment").orNull?.toBooleanStrict() ?: true
val dynamicSpeechPlayoutExperiment = providers.gradleProperty("dynamicSpeechPlayoutExperiment").orNull?.toBooleanStrict() ?: false
val bluetoothMediaRecognitionExperiment = providers.gradleProperty("bluetoothMediaRecognitionExperiment").orNull?.toBooleanStrict() ?: false

android {
    namespace = "io.github.ts3mobile.audio.opus"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("bool", "bluetooth_standard_output_experiment", bluetoothStandardOutputExperiment.toString())
        resValue("bool", "dynamic_speech_playout_experiment", "false")
        resValue("bool", "bluetooth_media_recognition_experiment", "false")

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DTS3_APM_ROOT=${apmExperimentRoot.orEmpty()}"
                arguments += "-DTS3_OPUS_ARCHIVE=${opusSourceArchive.orEmpty()}"
            }
        }
        if (apmExperimentRoot != null) testInstrumentationRunnerArguments["apmExperiment"] = "true"
    }

    buildTypes {
        debug {
            resValue("bool", "dynamic_speech_playout_experiment", dynamicSpeechPlayoutExperiment.toString())
            resValue("bool", "bluetooth_media_recognition_experiment", bluetoothMediaRecognitionExperiment.toString())
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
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

// Lock the resolved dependency graph of every configuration to the committed
// gradle.lockfile. The dependencyLocking block only sets policy;
// resolutionStrategy.activateDependencyLocking() is what attaches the lock
// state to each configuration. See docs/decisions/0004-take-ownership-of-ts3j-dependency.md.
dependencyLocking {
    lockMode.set(LockMode.STRICT)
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
