pluginManagement {
    includeBuild("build-logic")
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
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "EarLoft"
include(":app")
include(":wear")
include(":automotive")
include(":core:model")
include(":core:common")
include(":core:database")
include(":core:network")
include(":core:datasource")
include(":core:data")
include(":core:download")
include(":core:playback")
include(":core:designsystem")
include(":core:ui")
include(":core:wearsync")
