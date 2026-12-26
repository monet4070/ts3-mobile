plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
}

val audioComparison = providers.gradleProperty("audioComparison").orNull?.toBooleanStrict() ?: false
val performanceQa = providers.gradleProperty("performanceQa").orNull?.toBooleanStrict() ?: false

val debugInviteScheme =
    when {
        performanceQa -> "ts3server-perfqa"
        audioComparison -> "ts3server-audioqa"
        else -> "ts3server"
    }

android {
    namespace = "io.github.ts3mobile.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.ts3mobile.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 21
        versionName = "1.6.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        resValue("bool", "channel_files_probe_enabled", "true")
        manifestPlaceholders["appLabel"] = "@string/app_name"
        manifestPlaceholders["inviteScheme"] = "ts3server"
        buildConfigField("String", "INVITE_SCHEME", "\"ts3server\"")
        buildConfigField("boolean", "AUDIO_COMPARISON", "false")
    }

    buildTypes {
        debug {
            manifestPlaceholders["inviteScheme"] = debugInviteScheme
            buildConfigField("String", "INVITE_SCHEME", "\"$debugInviteScheme\"")
            resValue("bool", "desktop_identity_import_enabled", "true")
            if (audioComparison) {
                applicationIdSuffix = ".audioqa"
                versionNameSuffix = "-audioqa"
                manifestPlaceholders["appLabel"] = "TS3 Mobile Audio QA"
                buildConfigField("boolean", "AUDIO_COMPARISON", "true")
            }
            if (performanceQa) {
                applicationIdSuffix = ".perfqa"
                versionNameSuffix = "-perfqa"
                manifestPlaceholders["appLabel"] = "TS3 Mobile Performance QA"
            }
        }
        release {
            val desktopImport = providers.gradleProperty("desktopIdentityImportExperiment").getOrElse("false").toBoolean()
            resValue("bool", "desktop_identity_import_enabled", desktopImport.toString())
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes +=
            setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
            )
    }

    // Shared synthetic crypto vectors belong only to JVM/Android tests, never the application APK.
    sourceSets {
        getByName("test").resources.srcDir("src/testFixtures/resources")
        getByName("androidTest").assets.srcDir("src/testFixtures/resources")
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
    implementation(project(":audio-opus"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.markwon.core)
    implementation(libs.markwon.tables)
    implementation(libs.markwon.tasklist)
    implementation(libs.markwon.strikethrough)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
