pluginManagement {
    repositories {
        google() // Ensures AGP can be found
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
rootProject.name = "WallpaperChanger"
include(":app") // Or whatever your app module is named