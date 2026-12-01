import java.util.Properties

// Build configuration of the Pedal Player app module.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: the key lives outside the repository, in ~/.android/pedalplayer-release.properties
// (keys storeFile, storePassword, keyAlias, keyPassword). Without that file the build falls back to the
// local debug key, which is fine for tests but not for a published APK.
val releaseProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".android/pedalplayer-release.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = releaseProps.containsKey("storeFile")

android {
    namespace = "app.pedalplayer"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.pedalplayer"
        minSdk = 29 // Android 10; needed for InputDevice.isExternal (pedal detection)
        targetSdk = 35
        versionCode = 10
        versionName = "0.8.0"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(releaseProps.getProperty("storeFile"))
                storePassword = releaseProps.getProperty("storePassword")
                keyAlias = releaseProps.getProperty("keyAlias")
                keyPassword = releaseProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.media3:media3-exoplayer:1.5.0")
}
