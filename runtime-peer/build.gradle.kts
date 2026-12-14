plugins { alias(libs.plugins.android.library) }

@Suppress("UNCHECKED_CAST")
val verifiedSdk = rootProject.extra["qboardSdk"] as Provider<Map<String, String>>
val guestPin = groovy.json.JsonSlurper().parse(rootProject.file("gradle/native-guest.json")) as Map<*, *>
val sdk = verifiedSdk.map { info ->
    require(guestPin["sdkVersion"] == info.getValue("sdk_version")) {
        "The workspace adapter must be requalified against the selected QVAC SDK."
    }
    info
}
val sdkArchive = sdk.map { info ->
    val (group, artifact, version) = info.getValue("sdk_coordinate").split(':')
    File(info.getValue("repository_dir"), "${group.replace('.', '/')}/$artifact/$version/$artifact-$version.aar")
}
val sdkAddons = layout.buildDirectory.dir("verified-sdk-addons")
// Use native files from the verified AAR that Gradle actually packages, so the
// guest collision check never compares a stale detached copy of the SDK.
val extractSdkAddons = tasks.register<Sync>("extractVerifiedSdkAddons") {
    from(sdkArchive.map { zipTree(it) }) {
        include("jni/arm64-v8a/lib*.so")
        eachFile { path = path.removePrefix("jni/") }
    }
    includeEmptyDirs = false
    duplicatesStrategy = DuplicatesStrategy.FAIL
    into(sdkAddons)
}
fun generatedMembers(root: File) = root.walkTopDown()
    .filter { it.isFile }
    .map { it.relativeTo(root).invariantSeparatorsPath }
    .sorted().toList()

abstract class PrepareMobileGuest : Exec() {
    @get:OutputDirectory abstract val assets: DirectoryProperty
    @get:OutputDirectory abstract val libraries: DirectoryProperty
}
val prepareMobileGuest = tasks.register<PrepareMobileGuest>("prepareMobileGuest") {
    dependsOn(extractSdkAddons)
    workingDir(rootProject.layout.projectDirectory)
    val root = rootProject.layout.projectDirectory
    inputs.files(root.dir("native-guest").asFileTree.matching { include("prepare.mjs", "package*.json", "src/**", "licenses/**") })
    inputs.files(root.dir("workspace-agent").asFileTree.matching { include("package.json", "package-lock.json", "src/**") })
    inputs.file(root.file("gradle/native-guest.json"))
    inputs.dir(sdkAddons)
    inputs.property("nodeRuntime", providers.exec {
        commandLine("node", "-p", "JSON.stringify([process.platform,process.arch,process.versions])")
    }.standardOutput.asText.map { it.trim() })
    inputs.property("npmVersion", providers.exec {
        commandLine("npm", "--version")
    }.standardOutput.asText.map { it.trim() })
    val output = layout.buildDirectory.dir("generated/mobile-guest")
    val inventory = layout.buildDirectory.file("intermediates/mobile-guest-members.txt")
    outputs.file(inventory)
    val requiredAssets = listOf("qboard-native-agent.bundle", "qboard-prompt-frames.json")
    fun hasRequiredAssets(): Boolean = requiredAssets.all { member ->
        assets.file(member).get().asFile.let { it.isFile && it.length() > 0 }
    }
    // Gradle may ignore a new file under a task output. Rebuild before Android consumes it.
    outputs.upToDateWhen {
        val record = inventory.get().asFile
        hasRequiredAssets() && record.isFile && record.readLines() == generatedMembers(output.get().asFile)
    }
    doLast {
        check(hasRequiredAssets()) { "Native guest preparation did not produce the worker bundle and prompt frames." }
        val record = inventory.get().asFile
        record.parentFile.mkdirs()
        record.writeText(generatedMembers(output.get().asFile).joinToString("\n", postfix = "\n"))
    }
    assets.set(output.map { it.dir("assets") })
    libraries.set(output.map { it.dir("jni") })
    commandLine("node", "native-guest/prepare.mjs", "android", output.get().asFile, sdkAddons.get().asFile)
    if (gradle.startParameter.isOffline) args("--offline")
}
android {
    namespace = "org.example.qvackeyboard.peer"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
androidComponents {
    onVariants(selector().all()) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(prepareMobileGuest, PrepareMobileGuest::assets)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(prepareMobileGuest, PrepareMobileGuest::libraries)
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(libs.bare.kit.android)
    api(project(":workflows"))
    implementation(libs.coroutines.android); implementation(libs.serialization.json)
}
