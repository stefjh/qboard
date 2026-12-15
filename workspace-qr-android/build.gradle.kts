plugins { alias(libs.plugins.android.library) }

android {
    namespace = "org.example.qvackeyboard.workspaceqr"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    constraints {
        implementation(libs.guava.android) {
            because("CameraX and Media3 require a Guava version patched for CVE-2026-102554")
        }
    }
    // Align CameraX lifecycle coroutines with the app at compile time.
    implementation(libs.coroutines.android)
    implementation(project(":platform-android"))
    implementation(libs.androidx.activity)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
}
