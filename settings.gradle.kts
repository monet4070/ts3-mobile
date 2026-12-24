import groovy.json.JsonSlurper
import java.security.MessageDigest

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// Fail before compilation if the bundled fork differs from the pinned release.
fun verifyBundledVoiceReader(repository: File) {
    val manifest = JsonSlurper().parse(repository.resolve("ts3j-source-build.json")) as Map<*, *>
    val source = JsonSlurper().parse(file("tools/ts3j-source.lock.json")) as Map<*, *>
    require(manifest["sourceCommit"] == source["sourceCommit"] && manifest["version"] == source["version"]) {
        "Bundled TS3j does not match tools/ts3j-source.lock.json"
    }
    val version = source["version"] as String
    val module = repository.resolve("com/github/monet4070/ts3j/$version")
    val files =
        mapOf(
            "jarSha256" to module.resolve("ts3j-$version.jar"),
            "pomSha256" to module.resolve("ts3j-$version.pom"),
        )
    for ((key, input) in files) {
        val hash = MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString("") { "%02x".format(it) }
        require(hash == manifest[key]) {
            "Bundled TS3j does not match ${input.name}. Rebuild from the pinned source as described in tools/ts3j-patches/README.md."
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val voiceTimingRepository = providers.gradleProperty("ts3jVoiceTimingRepository").orNull
        val sourceRepository = providers.gradleProperty("ts3jSourceRepository").orNull
        require(voiceTimingRepository == null || sourceRepository == null) { "Select only one local TS3j repository" }
        val localRepository = file(voiceTimingRepository ?: sourceRepository ?: "libs/ts3j")
        require(localRepository.isDirectory) { "Build the selected local TS3j repository first" }
        if (voiceTimingRepository == null && sourceRepository == null) verifyBundledVoiceReader(localRepository)
        exclusiveContent {
            forRepository { maven { url = uri(localRepository) } }
            filter { includeModule("com.github.monet4070", "ts3j") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "Ts3Mobile"
include(":app")
include(":ts3-protocol")
include(":audio-opus")

