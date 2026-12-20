plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.gamemodstudio.portshell"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gamemodstudio.portshell"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
        }
    }

    androidResources {
        noCompress += listOf(
            "json", "png", "jpg", "jpeg", "webp", "ogg", "m4a", "mp3", "wav",
            "wasm", "wolf", "rpgmvo", "rpgmvm", "rpgmvp", "js", "html", "css",
            "ttf", "otf", "woff", "woff2", "pck", "dat", "mps"
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(libs.nanohttpd)
}
