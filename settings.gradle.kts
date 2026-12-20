pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "GameModStudio"

include(":app")
include(":core-model")
include(":core-ui")
include(":core-db")
include(":core-parser")
include(":feature-translator")
include(":feature-modder")
include(":feature-exporter")
include(":feature-runner")
include(":port-shell")
