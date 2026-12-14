plugins {
    alias(libs.plugins.android.application)
}

val nativePackaging = providers.gradleProperty("nativePackaging").getOrElse("compressed")
require(nativePackaging in setOf("compressed", "mmap")) { "nativePackaging must be compressed or mmap" }
val qboardApplicationId = "io.github.stefjh.qboard"
val qboardVersionCode = providers.gradleProperty("qboardVersionCode").get().toInt()
val qboardVersionName = providers.gradleProperty("qboardVersionName").get()
dependencyLocking {
    lockAllConfigurations()
    lockFile.set(layout.projectDirectory.file("gradle/qvac-development-workspace.lockfile"))
}
extra["qboardBuildMetadata"] = mapOf(
    "application_id" to qboardApplicationId,
    "ime_component" to "$qboardApplicationId/org.example.qvackeyboard.capture.LocalSpeechInputMethodService",
    "version_code" to qboardVersionCode,
    "version_name" to qboardVersionName,
    "capabilities" to listOf("local-inference", "workspace-agent"),
)

// Keep the font outside Git. Offline builds can supply the same
// pinned input from a source checkout. Only the verified resource enters the APK.
abstract class PrepareGeist : Exec() {
    @get:OutputDirectory abstract val resources: DirectoryProperty
}
val prepareGeist = tasks.register<PrepareGeist>("prepareGeist") {
    val script = rootProject.file("tools/prepare-geist.py")
    inputs.files(script, file("licenses/Geist-provenance.json"), file("src/main/assets/licenses/Geist-OFL.txt"))
    resources.set(layout.buildDirectory.dir("generated/geist/res"))
    commandLine("python3", "-B", script, resources.get().asFile)
    val source = providers.gradleProperty("qboardGeistFile").orNull
    if (source != null) {
        val local = rootProject.file(source)
        inputs.file(local)
        args("--source", local)
    }
    if (gradle.startParameter.isOffline) args("--offline")
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(prepareGeist, PrepareGeist::resources)
        project.extra["qboardMergedManifest:${variant.buildType}"] = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
    }
}

android {
    // A source archive has no Git checkout, and a dirty checkout reports its parent commit.
    // The release recipe and candidate manifest bind the source and APK outside the binary.
    buildTypes.named("release") { vcsInfo.include = false }

    // Namespace is implementation-only; the release application ID owns public installs.
    namespace = "org.example.qvackeyboard"
    compileSdk = libs.versions.compileSdk.get().toInt()

    // Smaller delivery without deleting CPU/GPU libraries. Android extracts these
    // files on install; mmap remains available for comparison/storage trade-offs.
    packaging { jniLibs { useLegacyPackaging = nativePackaging == "compressed" } }

    defaultConfig {
        applicationId = qboardApplicationId
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // The pinned model addons target android-arm64. Bare Kit also ships
        // other ABIs; advertising those alone produces an installable but unusable IME.
        ndk.abiFilters.add("arm64-v8a")
        versionCode = qboardVersionCode
        versionName = qboardVersionName
        manifestPlaceholders["qvacDevelopmentEnabled"] = "true"
    }
    sourceSets["main"].kotlin.directories.add("src/mesh/kotlin")
    for (buildType in listOf("debug", "release")) {
        sourceSets.getByName(buildType).manifest.srcFile("src/sdk/AndroidManifest.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// AGP 9 supplies Kotlin for Android; do not also apply kotlin-android.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":workflows"))
    implementation(project(":platform-android"))
    implementation(project(":runtime-qvac"))
    implementation(project(":workspace-qr-android"))
    implementation(project(":runtime-peer"))
    implementation(libs.serialization.json)
    testImplementation("junit:junit:4.13.2")
}
