plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(libs.versions.java.get().toInt())
}

dependencies {
    api(project(":core"))
    api(libs.coroutines.core)
    testImplementation("junit:junit:4.13.2")
}
