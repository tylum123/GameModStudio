import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val debugDeepSeekKey = localProps.getProperty("DEEPSEEK_API_KEY", "")
    .trim()
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
val debugDeepSeekBaseUrl = localProps.getProperty("DEEPSEEK_BASE_URL", "").trim()
val debugDeepSeekModel = localProps.getProperty("DEEPSEEK_MODEL", "").trim()
val debugDeepSeekAnthropic = localProps.getProperty("DEEPSEEK_PROTOCOL", "").trim().equals("anthropic", ignoreCase = true)

android {
    namespace = "com.gamemodstudio.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gamemodstudio.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 34
        versionName = "1.3.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            buildConfigField("String", "DEFAULT_DEEPSEEK_API_KEY", "\"$debugDeepSeekKey\"")
            buildConfigField("String", "DEFAULT_DEEPSEEK_BASE_URL", "\"$debugDeepSeekBaseUrl\"")
            buildConfigField("String", "DEFAULT_DEEPSEEK_MODEL", "\"$debugDeepSeekModel\"")
            buildConfigField("boolean", "DEFAULT_DEEPSEEK_ANTHROPIC_PROTOCOL", "$debugDeepSeekAnthropic")
        }
        release {
            buildConfigField("String", "DEFAULT_DEEPSEEK_API_KEY", "\"\"")
            buildConfigField("String", "DEFAULT_DEEPSEEK_BASE_URL", "\"\"")
            buildConfigField("String", "DEFAULT_DEEPSEEK_MODEL", "\"\"")
            buildConfigField("boolean", "DEFAULT_DEEPSEEK_ANTHROPIC_PROTOCOL", "false")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Prevent aapt2 from compressing game asset payloads or bundled port-shell template APK
    androidResources {
        noCompress += listOf("json", "png", "jpg", "ogg", "m4a", "wasm", "wolf", "apk")
    }

    sourceSets {
        getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/port-shell-assets"))
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core-model"))
    implementation(project(":core-ui"))
    implementation(project(":core-db"))
    implementation(project(":core-parser"))
    implementation(project(":feature-translator"))
    implementation(project(":feature-modder"))
    implementation(project(":feature-exporter"))
    implementation(project(":feature-runner"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    implementation("com.github.luben:zstd-jni:1.5.6-6@aar")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

val bundlePortShellTemplate by tasks.registering(Copy::class) {
    dependsOn(":port-shell:assembleDebug")
    from(project(":port-shell").layout.buildDirectory.file("outputs/apk/debug/port-shell-debug.apk"))
    into(layout.buildDirectory.dir("generated/port-shell-assets/port-templates"))
    rename { "gms-web-shell.apk" }
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(bundlePortShellTemplate)
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    doLast {
        val apkFile = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        if (apkFile.isFile) {
            val dest = rootProject.file("GameModStudio-debug.apk")
            apkFile.copyTo(dest, overwrite = true)
            logger.lifecycle("Copied debug APK -> ${dest.absolutePath}")
        }
    }
}
