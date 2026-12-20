pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "pitstop"

// :core   — pure Kotlin: OpenUI Lang parsing + the driver-safety compiler (unit-tested on the JVM)
// :app    — the Android Auto app (Car App Library) that renders what :core compiles
include(":core", ":app")
