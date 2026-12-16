pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "tape-truth"

// Pure-Kotlin core: builds and tests anywhere with a JDK (spec §5.1).
include(":core:measure", ":core:verdict", ":core:evidence")
