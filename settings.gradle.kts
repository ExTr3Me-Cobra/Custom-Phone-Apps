pluginManagement {
    repositories {
        google()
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
rootProject.name = "LabelRescue"
include(":core", ":mltools")
// The PC runner's offline box has no Android SDK (and builds no app): it sets LR_NO_APP=1.
if (providers.environmentVariable("LR_NO_APP").orNull == null) include(":app")
