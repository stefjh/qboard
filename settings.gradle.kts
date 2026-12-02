pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// Fail early if an older development invocation requests a different product.
for (name in listOf("qvacDevelopment", "qboardPublication", "qvacNativeGuest")) {
    require(providers.gradleProperty(name).getOrElse("true") == "true") {
        "QBoard includes local inference and Desktop pairing. Development variants are on dev."
    }
}
require(providers.gradleProperty("acceptanceTools").orNull != "true") {
    "The device acceptance fixture is in the ready-review-2026-12-02 snapshot."
}

fun sdkOutput(option: String): Provider<String> = providers.exec {
    commandLine("python3", "-B", settingsDir.resolve("tools/verify-qvac-development.py"), option)
}.standardOutput.asText

// Repository discovery needs no SDK artifacts. Any resolution of its exclusive
// group must verify the exact same repository, including with a warm Gradle cache.
val sdkRepository = sdkOutput("--repository-path").map { File(it.trim()) }
val verifiedSdk = sdkOutput("--build-info").zip(sdkRepository) { json, repository ->
    @Suppress("UNCHECKED_CAST")
    val info = groovy.json.JsonSlurper().parseText(json) as Map<String, String>
    check(File(info.getValue("repository_dir")) == repository) { "SDK selection changed during this build" }
    info
}
gradle.beforeProject {
    if (path == ":") extra["qboardSdk"] = verifiedSdk
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "io.tether") verifiedSdk.get()
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { maven { setUrl(sdkRepository) } }
            filter { includeGroup("io.tether") }
        }
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter {
                includeGroup("com.github.holepunchto.bare-kit-kotlin")
                includeGroup("com.github.holepunchto.bare-rpc-kotlin")
                includeGroup("com.github.holepunchto.bare-stow-host-kotlin")
                includeGroup("com.github.holepunchto.compact-encoding-kotlin")
            }
        }
    }
}

rootProject.name = "QvacKeyboard"

include(":app")
include(":core")
include(":workflows")
include(":platform-android")
include(":runtime-qvac")

require(listOf("qvacMesh", "pairedComputerProbe", "remoteInference")
    .none { providers.gradleProperty(it).orNull == "true" }) {
    "Only local inference and the QV.AC workspace adapter belong to this publication."
}
include(":workspace-qr-android", ":runtime-peer")
