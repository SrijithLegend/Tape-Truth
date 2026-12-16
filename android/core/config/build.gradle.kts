plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.tapetruth.config"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // Ship the backend's seed config as an asset: one source of truth, works offline on first run.
    sourceSets { getByName("main") { assets.directories += "../../../backend/config" } }
}

dependencies {
    api(project(":core:measure"))
    api(project(":core:verdict"))
    api(project(":core:network"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}
