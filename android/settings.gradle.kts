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
        maven { url = uri("https://jitpack.io") } // blessed-kotlin (vendored openScale drivers)
    }
}

rootProject.name = "Chompass"
include(":app", ":core:model", ":core:data", ":core:ai")
include(":feature:diary", ":feature:coach", ":feature:fitness", ":feature:settings")
