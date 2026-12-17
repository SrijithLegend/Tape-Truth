pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "tape-truth"

// Pure-Kotlin core: builds and tests anywhere with a JDK (spec §5.1).
include(":core:measure", ":core:verdict", ":core:evidence")

// Android modules need an SDK (local.properties sdk.dir or ANDROID_HOME). Without one, the
// pure core above still builds, so the lab tooling and CI on a plain JDK keep working.
val hasSdk = file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") } ||
    System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null
if (hasSdk) {
    include(":app", ":feature:inspect", ":feature:history", ":feature:auth")
    include(":core:capture", ":core:data", ":core:network", ":core:config", ":core:ui")
}
if (hasSdk) {
    // Phase 0 lab capture tool lives with the validation tooling but builds with this project.
    include(":capture-app")
    project(":capture-app").projectDir = file("../validation/capture-app")
}
