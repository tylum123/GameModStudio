plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// Keep build outputs on a short ASCII path when the workspace lives under a non-ASCII
// Windows folder (e.g. OneDrive\Máy tính) so JDK 17 @argfile test workers and AGP build cleanly.
allprojects {
    val rootPath = rootProject.projectDir.absolutePath
    if (rootPath.any { it.code > 127 }) {
        val base = java.io.File(System.getProperty("user.home"), ".gms-build")
        val sub = path.trimStart(':').replace(':', '/').ifEmpty { "root" }
        layout.buildDirectory.set(java.io.File(base, sub))
    }
}
