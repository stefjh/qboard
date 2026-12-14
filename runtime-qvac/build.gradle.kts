plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.example.qvackeyboard.runtime.qvac"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents.onVariants { variant ->
    variant.sources.kotlin?.addStaticSourceDirectory("src/sdk/kotlin")
    variant.sources.assets?.addStaticSourceDirectory("src/sdk/assets")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    @Suppress("UNCHECKED_CAST")
    val sdk = rootProject.extra["qboardSdk"] as Provider<Map<String, String>>
    implementation(sdk.map { it.getValue("sdk_coordinate") })
    implementation(libs.serialization.json)
    testImplementation("junit:junit:4.13.2")
    api(project(":core"))
    api(project(":workflows"))
}
