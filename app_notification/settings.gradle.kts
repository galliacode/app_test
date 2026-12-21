// Builds without internet: everything Gradle downloads normally is in offline-repo/.
// Delete or rename that folder to fetch from the internet instead (e.g. to upgrade).
pluginManagement {
    repositories {
        val offlineRepo = settingsDir.resolve("offline-repo")
        if (offlineRepo.isDirectory) {
            maven { url = offlineRepo.toURI() }
        } else {
            google()
            mavenCentral()
            gradlePluginPortal()
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val offlineRepo = settingsDir.resolve("offline-repo")
        if (offlineRepo.isDirectory) {
            maven { url = offlineRepo.toURI() }
        } else {
            google()
            mavenCentral()
        }
    }
}

rootProject.name = "WsNotifier"
include(":app")
