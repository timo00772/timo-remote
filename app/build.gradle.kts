plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.timo.remote"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.timo.remote"
        minSdk = 24
        targetSdk = 34
        versionCode = 15
        versionName = "3.0"
    }

    signingConfigs {
        create("permanent") {
            storeFile = file("timo-remote.jks")
            storePassword = "TimoRemote2026!"
            keyAlias = "timoremote"
            keyPassword = "TimoRemote2026!"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("permanent")
        }
        debug {
            signingConfig = signingConfigs.getByName("permanent")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
}
