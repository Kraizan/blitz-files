plugins {
    id("com.android.application") version "9.5.3"
}

android {
    namespace = "app.blitzfiles.compare"
    compileSdk = 36
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "app.blitzfiles.compare"
        minSdk = 33
        targetSdk = 36
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
