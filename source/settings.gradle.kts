pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // Only for the phone installer's ADB library (libadb-android), and nothing else.
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.MuntashirAkon(\\..*)?") } }
    }
}
rootProject.name = "Veil"
include(":app")       // Veil, the TV launcher
include(":installer") // Veil Installer, the phone app that installs Veil on a TV without a computer
