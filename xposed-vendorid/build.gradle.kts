plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.hcw7882.airpodsconnect.xposed"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.hcw7882.airpodsconnect.xposed"
        minSdk = 35
        targetSdk = 37
        versionCode = 4
        versionName = "0.4.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly(libs.xposed.api)
}
