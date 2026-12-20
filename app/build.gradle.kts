plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.xol.terminal"
    compileSdk = 34
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "dev.xol.terminal"
        minSdk = 24
        // targetSdk 28 on purpose: like Termux, this keeps the app allowed to exec files it
        // unpacks into its own storage (proot + the Ubuntu rootfs). Not meant for Google Play.
        targetSdk = 28
        versionCode = 2
        versionName = "1.1.0"

        ndk { abiFilters += listOf("arm64-v8a") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so `assembleRelease` output installs right away.
            // Replace with your own keystore before distributing.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        // proot is executed straight from nativeLibraryDir, so the .so files must be extracted.
        jniLibs { useLegacyPackaging = true }
    }

    sourceSets {
        getByName("main") { java.srcDirs("src/main/kotlin") }
    }

    lint {
        abortOnError = false
        disable += listOf("ExpiredTargetSdkVersion", "OldTargetApi")
    }
}

dependencies {
    // Apache-2.0, reads the ubuntu-base .tar.gz without root.
    implementation("org.apache.commons:commons-compress:1.26.2")
    // Debian's rootfs ships as .tar.xz (public domain).
    implementation("org.tukaani:xz:1.9")
}
