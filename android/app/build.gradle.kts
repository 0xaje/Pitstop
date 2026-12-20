plugins {
    id("com.android.application")
}

android {
    namespace = "dev.pitstop.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.pitstop.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // The backend, reached over `adb reverse tcp:8797 tcp:8797` during development.
        buildConfigField("String", "PITSTOP_SERVER", "\"http://127.0.0.1:8797\"")
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The library spec the server exports is the app's only copy of the component library.
    sourceSets["main"].assets.directories += "../../shared"
}

kotlin {
    compilerOptions { optIn.add("com.openui.lang.OpenUIInternalApi") }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.car.app:app:1.8.0")
    implementation("androidx.car.app:app-projected:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
}
