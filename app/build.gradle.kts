plugins {
    id("com.android.application")
}

fun setting(name: String, default: String): String = providers.gradleProperty(name).getOrElse(default)

// Static page from /docs that forwards a tapped link into the app.
val joinHost = "sarrdai.github.io"
val joinPath = "/FamilySupport/"

android {
    namespace = "io.github.sarrdai.familysupport"
    compileSdk = 37

    defaultConfig {
        applicationId = namespace
        minSdk = 26
        targetSdk = 36
        versionName = setting("versionName", "0.0.1")
        versionCode = setting("versionCode", "1").toInt()
        manifestPlaceholders += mapOf("joinHost" to joinHost, "joinPath" to joinPath)
        buildConfigField("String", "JOIN_PAGE_URL", "\"https://$joinHost$joinPath\"")
        // Only the introduction runs over this server. Override with -PsignalingUrl=https://host/ to self-host.
        buildConfigField("String", "SIGNALING_URL", "\"${setting("signalingUrl", "https://0.peerjs.com/")}\"")
    }

    // One small APK per processor type instead of a big one containing everything.
    splits.abi {
        isEnable = true
        reset()
        include(*setting("abis", "arm64-v8a,armeabi-v7a").split(",").toTypedArray())
        isUniversalApk = false
    }

    signingConfigs {
        System.getenv("KEYSTORE_FILE")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "familysupport"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures.buildConfig = true
    // Compresses the WebRTC library, which halves the download.
    packaging.jniLibs.useLegacyPackaging = true
    packaging.resources.excludes += setOf("META-INF/**", "kotlin/**", "okhttp3/**", "DebugProbesKt.bin")
    dependenciesInfo.includeInApk = false

    lint {
        warningsAsErrors = true
        // Updates are a deliberate decision, not a build failure.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi", "ChromeOsAbiSupport")
        // Suggests a folder name for the adaptive icon that the resource compiler rejects.
        disable += "ObsoleteSdkInt"
        // The icons are the official Material ones.
        disable += "VectorPath"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.google.zxing:core:3.6.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
}
