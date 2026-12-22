plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ahnafatef10.streamsniffer"
    // 36 = Android 16. Google Play asks for this target from 31 August 2026.
    // Needs Android Gradle plugin 8.9.1 or newer (and Gradle 8.11.1 or newer) and the "Android 16 (API 36)" SDK platform.
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.ahnafatef10.streamsniffer"
        minSdk = 29
        targetSdk = 36
        versionCode = 20
        versionName = "5.1"
        ndk {
            // Phone CPUs only. Keeps the APK much smaller. (Test builds also get a computer-type chip, see buildTypes.)
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        debug {
            // Test builds also run on computer-type emulators and Chromebooks (x86_64). The release build stays phone-only.
            // All three are listed so this is right however Gradle combines it with the list above.
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }
    }

    // yt-dlp, Python and FFmpeg ship as native libs and must be unpacked on install
    packaging {
        jniLibs.useLegacyPackaging = true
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
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    // Page hooks: document-start script and the safe report channel (WebViewCompat). 1.12.1 is the last release
    // that I expect to build with this toolchain; newer ones may ask for a newer one.
    implementation("androidx.webkit:webkit:1.12.1")
    // Daily background update of yt-dlp
    implementation("androidx.work:work-runtime-ktx:2.10.0")
}