import groovy.json.JsonOutput
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

fun verifyCandidateManifest(file: File, metadata: Map<String, Any>, buildType: String, workerPolicy: File) {
    val android = "http://schemas.android.com/apk/res/android"
    val document = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder().parse(file)
    val root = document.documentElement
    val app = root.getElementsByTagName("application").item(0) as Element
    val packageId = metadata.getValue("application_id") as String
    fun elements(parent: Element, tag: String): List<Element> = parent.getElementsByTagName(tag).let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }
    }
    fun name(element: Element) = element.getAttributeNS(android, "name")
    fun className(element: Element) = name(element).let { if (it.startsWith('.')) packageId + it else it }
    val capabilities = metadata.getValue("capabilities") as List<*>
    val local = "local-inference" in capabilities
    val workspace = "workspace-agent" in capabilities
    val expectedPermissions = buildSet {
        add("android.permission.RECORD_AUDIO")
        if (local) add("android.permission.INTERNET")
        if (workspace) add("android.permission.CAMERA")
    }
    val permissionTags = listOf("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m")
    val platformPermissions = permissionTags.flatMap { elements(root, it) }.map(::name)
        .filter { it.startsWith("android.permission.") }.toSet()
    check(platformPermissions == expectedPermissions) { "Merged manifest platform permissions differ from the build profile" }
    check(root.getAttribute("package") == packageId &&
        root.getAttributeNS(android, "versionCode") == metadata.getValue("version_code").toString() &&
        root.getAttributeNS(android, "versionName") == metadata.getValue("version_name")) { "Merged manifest package or version differs" }
    check(app.getAttributeNS(android, "allowBackup") == "false" &&
        app.getAttributeNS(android, "usesCleartextTraffic") == "false" &&
        !app.hasAttributeNS(android, "networkSecurityConfig")) { "Merged manifest backup or network policy differs" }
    check((app.getAttributeNS(android, "debuggable") == "true") == (buildType == "debug") &&
        app.getAttributeNS(android, "testOnly") != "true") { "Candidate debug/test flags differ from its build type" }
    val setup = "org.example.qvackeyboard.settings.SettingsActivity"
    val scanner = "org.example.qvackeyboard.workspaceqr.WorkspaceQrActivity"
    val activities = elements(app, "activity")
    check(activities.map(::className).toSet() == setOf(setup) + if (workspace) setOf(scanner) else emptySet()) {
        "Candidate contains an unintended activity"
    }
    check(activities.all { (it.getAttributeNS(android, "exported") == "true") == (className(it) == setup) }) {
        "Only the launcher activity may be exported"
    }
    fun enabled(element: Element) = !element.hasAttributeNS(android, "enabled") ||
        element.getAttributeNS(android, "enabled") == "true"
    check(enabled(app) && enabled(activities.single { className(it) == setup })) { "Settings launcher is disabled" }
    val workers = Properties().apply { workerPolicy.reader().use { load(it) } }
    check(className(app) == workers.remove("application") && !app.hasAttributeNS(android, "process")) {
        "Unexpected application class or process"
    }
    val services = elements(app, "service")
    for ((worker, process) in workers) {
        val service = services.single { className(it) == worker }
        check(enabled(service) && service.getAttributeNS(android, "exported") == "false" &&
            service.getAttributeNS(android, "process") == process) { "Unexpected worker declaration: $worker" }
    }
    val launchers = activities.filter { activity ->
        elements(activity, "intent-filter").any { filter ->
            elements(filter, "action").any { name(it) == "android.intent.action.MAIN" } &&
                elements(filter, "category").any { name(it) == "android.intent.category.LAUNCHER" }
        }
    }
    check(launchers.map(::className) == listOf(setup)) { "Unexpected launcher activity" }
    val legacy = elements(app, "activity-alias").single()
    check(className(legacy) == "org.example.qvackeyboard.mock.MockSetupActivity" &&
        legacy.getAttributeNS(android, "targetActivity") == setup &&
        legacy.getAttributeNS(android, "exported") == "true" && elements(legacy, "intent-filter").isEmpty()) {
        "Expected the original Settings component to remain an explicit alias"
    }
    check(elements(app, "provider").all { it.getAttributeNS(android, "exported") == "false" }) {
        "Candidate contains an unexpected public provider"
    }
    check(elements(app, "receiver").all {
        className(it) == "androidx.profileinstaller.ProfileInstallReceiver" &&
            it.getAttributeNS(android, "permission") == "android.permission.DUMP"
    }) { "Candidate contains an unreviewed broadcast receiver" }
    val ime = services.single { service ->
        elements(service, "action").any { name(it) == "android.view.InputMethod" }
    }
    check("$packageId/${className(ime)}" == metadata.getValue("ime_component") &&
        ime.getAttributeNS(android, "enabled") == local.toString() &&
        ime.getAttributeNS(android, "exported") == "true" &&
        ime.getAttributeNS(android, "permission") == "android.permission.BIND_INPUT_METHOD") { "Merged manifest IME differs from the build profile" }
    val descriptor = elements(ime, "meta-data").single { it.parentNode === ime && name(it) == "android.view.im" }
    check(descriptor.getAttributeNS(android, "resource") == "@xml/mock_input_method") { "Wrong IME descriptor" }
    check(elements(app, "service").all { it === ime || it.getAttributeNS(android, "exported") == "false" }) {
        "Only the system-bound IME may be exported"
    }
}

fun candidateDigest(input: InputStream): String = input.use {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(1024 * 1024)
    while (true) {
        val length = it.read(buffer)
        if (length < 0) break
        digest.update(buffer, 0, length)
    }
    digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}

// One verification path for development and unsigned public APKs. The artifact
// identity, manifest and dependency closure are bound together before acceptance.
project(":app") {
    afterEvaluate {
        @Suppress("UNCHECKED_CAST")
        val metadata = (extra["qboardBuildMetadata"] as Map<String, Any>).toMutableMap()
        val capabilities = metadata.getValue("capabilities") as List<*>
        val workspace = "workspace-agent" in capabilities
        @Suppress("UNCHECKED_CAST")
        val sdk = rootProject.extra["qboardSdk"] as Provider<Map<String, String>>
        val provenance = sdk.map { info ->
            listOf("source_revision", "sdk_version", "artifact_set_sha256", "cache_origin").associateWith(info::getValue)
        }
        metadata["schema"] = "qboard-apk-candidate-1"
        val audit = rootProject.layout.projectDirectory.file("tools/apk-audit.py")
        val sourceRevision = providers.provider {
            val root = rootProject.projectDir
            fun git(vararg args: String): String? {
                val command = providers.exec {
                    workingDir(root)
                    commandLine("git", *args)
                    environment("GIT_OPTIONAL_LOCKS", "0")
                    isIgnoreExitValue = true
                }
                return if (command.result.get().exitValue == 0) command.standardOutput.asText.get().trim() else null
            }
            if (root.resolve(".git").exists() && git("status", "--porcelain", "--untracked-files=normal") == "")
                git("rev-parse", "--verify", "HEAD").orEmpty() else ""
        }
        for (buildType in listOf("debug", "release")) {
            val suffix = buildType.replaceFirstChar { it.uppercaseChar() }
            val apkName = if (buildType == "release") "app-release-unsigned.apk" else "app-debug.apk"
            val apk = layout.buildDirectory.file("outputs/apk/$buildType/$apkName")
            val manifest = layout.buildDirectory.file("outputs/apk/$buildType/qboard-candidate.json")
            val mergedManifest = providers.provider {
                @Suppress("UNCHECKED_CAST")
                (extra["qboardMergedManifest:$buildType"] as Provider<RegularFile>)
            }.flatMap { it }
            val runtimeGraph = providers.provider {
                configurations.getByName("${buildType}RuntimeClasspath").incoming.resolutionResult.allComponents.mapNotNull { component ->
                    when (val id = component.id) {
                        is ModuleComponentIdentifier -> "${id.group}:${id.module}:${id.version}"
                        is ProjectComponentIdentifier -> id.projectPath
                        else -> null
                    }
                }.sorted()
            }
            val verifyLibraries = tasks.register<Exec>("verify${suffix}PackagedWorkersAndNativeLibraries") {
                group = "verification"
                description = "Verify that the packaged native libraries exclude FFmpeg."
                dependsOn("assemble$suffix")
                inputs.file(audit)
                inputs.file(apk).withPathSensitivity(PathSensitivity.NONE)
                commandLine("python3", audit.asFile.absolutePath, apk.get().asFile.absolutePath,
                    "--require-no-ffmpeg", "--quiet")
                if ("local-inference" in capabilities) {
                    val pin = rootProject.layout.projectDirectory.file("docs/release-evidence/sdk-worker.sha256")
                    inputs.file(pin)
                    args("--sdk-worker-pin", pin.asFile.absolutePath)
                }
                if (workspace) {
                    val pin = rootProject.layout.projectDirectory.file("docs/release-evidence/guest-worker.sha256")
                    inputs.file(pin)
                    args("--guest-worker-pin", pin.asFile.absolutePath)
                }
            }
            tasks.register("verify${suffix}PackageLicenses") {
                description = "Legacy alias for the $buildType packaged worker and native library checks."
                dependsOn(verifyLibraries)
            }
            tasks.register("write${suffix}CandidateManifest") {
                group = "verification"
                description = "Build and verify the exact $buildType APK for synthetic acceptance."
                dependsOn(verifyLibraries)
                inputs.file(apk).withPathSensitivity(PathSensitivity.NONE)
                val workerPolicy = rootProject.file("gradle/release-workers.properties")
                inputs.file(workerPolicy).withPathSensitivity(PathSensitivity.RELATIVE)
                inputs.file(mergedManifest).withPathSensitivity(PathSensitivity.NONE)
                inputs.property("configuration", JsonOutput.toJson(metadata))
                inputs.property("sdk", provenance)
                inputs.property("runtimeGraph", runtimeGraph)
                inputs.property("qboardSourceRevision", sourceRevision)
                outputs.file(manifest)
                doLast {
                    verifyCandidateManifest(mergedManifest.get().asFile, metadata, buildType, workerPolicy)
                    val graph = runtimeGraph.get()
                    check(":runtime-http" !in graph && graph.none { it.startsWith("com.squareup.okhttp3:") }) {
                        "Publication contains an unintended HTTP inference capability"
                    }
                    val projects = setOf(":app", ":core", ":workflows", ":platform-android", ":runtime-qvac") +
                        if (workspace) setOf(":runtime-peer", ":workspace-qr-android") else emptySet()
                    check(graph.filter { it.startsWith(":") }.toSet() == projects) {
                        "Resolved dependency graph differs from the selected publication capabilities"
                    }
                    val sdkModules = graph.filter { it.startsWith("io.tether:") }
                    check(sdk.get().getValue("sdk_coordinate") in sdkModules) {
                        "Resolved SDK differs from the reviewed selection"
                    }
                    val evidence = metadata + mapOf("sdk" to provenance.get(), "build_type" to buildType,
                        "apk_sha256" to candidateDigest(apk.get().asFile.inputStream()),
                        "runtime_dependencies" to graph)
                    val identified = sourceRevision.get().takeIf { it.isNotEmpty() }?.let {
                        evidence + ("qboard_revision" to it)
                    } ?: evidence
                    val destination = manifest.get().asFile.toPath()
                    val temporary = Files.createTempFile(destination.parent, ".candidate-", ".json")
                    try {
                        Files.writeString(temporary, JsonOutput.prettyPrint(JsonOutput.toJson(identified)) + "\n")
                        Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } finally { Files.deleteIfExists(temporary) }
                }
            }
        }
    }
}

// Keep each library on the same dependency locks as the full keyboard build.
subprojects {
    if (path != ":app") {
        dependencyLocking {
            lockAllConfigurations()
            lockFile.set(layout.projectDirectory.file("gradle/qvac-development.lockfile"))
        }
    }
}
