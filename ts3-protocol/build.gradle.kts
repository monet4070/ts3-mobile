import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktlint)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.ts3j)
    implementation(libs.kotlinx.coroutines.core)

    constraints {
        implementation("org.bouncycastle:bcprov-jdk15on:1.67")
        implementation("commons-lang:commons-lang:2.6")
        implementation("dnsjava:dnsjava:2.1.8")
        implementation("org.ini4j:ini4j:0.5.1")
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
