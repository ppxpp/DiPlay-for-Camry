plugins { alias(libs.plugins.android.application) }

android {
    namespace = "com.shilapi.xcertplay.ipodprobe"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.10.2"
        }
    }
    defaultConfig {
        // Same installation identity as :mobile so the probe replaces DiPlay on the test car.
        // WARNING: installing this APK replaces the existing DiPlay app with the same package.
        applicationId = "com.gtmc.app.fengyunyx.b819"
        minSdk = 23
        targetSdk = 23
        // Same versionCode as the current DiPlay build (6000). Equal-version `adb install -r`
        // replaces the app; if the car has a newer DiPlay, use `adb install -r -d`.
        versionCode = 6000
        versionName = "ipod-channel-probe-0.1.0"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }
    lint { abortOnError = false }
}

dependencies {
    implementation(project(":pioneer-adapter"))
    implementation(project(":shared"))
    coreLibraryDesugaring(libs.desugar.jdk.libs)
}