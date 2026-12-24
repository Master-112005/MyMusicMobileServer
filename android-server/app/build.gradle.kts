import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseKeystore: String? = System.getenv("HOMETUNES_KEYSTORE")

val appVersionName = "1.4.0"
val appVersionCode = 10400

android {
    namespace = "com.mymusic.server"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mymusic.server"
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // Signing is opt-in. CI decodes the keystore secret into a temporary file
    // and sets HOMETUNES_KEYSTORE; a local clone without secrets still builds
    // an unsigned release or a debug APK. Never commit a keystore or password.
    if (!releaseKeystore.isNullOrBlank()) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("HOMETUNES_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HOMETUNES_KEY_ALIAS")
                keyPassword = System.getenv("HOMETUNES_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (!releaseKeystore.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

/**
 * Builds the shared Rust server library with cargo-ndk for both Android ABIs.
 * The Kotlin layer only talks to it through com.mymusic.server.NativeBridge.
 */
val ndkHome: String = run {
    System.getenv("ANDROID_NDK_HOME")?.takeIf { it.isNotBlank() }?.let { return@run it }
    val local = Properties()
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
        localFile.inputStream().use(local::load)
    }
    local.getProperty("ndk.dir")?.takeIf { it.isNotBlank() }?.let { return@run it }
    val sdk = System.getenv("ANDROID_HOME")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: local.getProperty("sdk.dir")
    if (!sdk.isNullOrBlank()) {
        File(sdk, "ndk")
            .listFiles()
            ?.filter { it.isDirectory }
            ?.maxByOrNull { it.name }
            ?.let { return@run it.absolutePath }
    }
    ""
}

val skipRustBuild: Boolean =
    providers.gradleProperty("skipRustBuild").orNull.equals("true", ignoreCase = true)

val cargoBuildAndroid by tasks.registering(Exec::class) {
    group = "rust"
    description = "Compiles the MyMusicServer Rust library for Android with cargo-ndk."
    workingDir = rootProject.projectDir.parentFile
    onlyIf { !skipRustBuild }
    doFirst {
        if (ndkHome.isBlank()) {
            throw GradleException(
                "Android NDK not found. Install NDK 27 with sdkmanager, or set ANDROID_NDK_HOME / ndk.dir.",
            )
        }
        environment("ANDROID_NDK_HOME", ndkHome)
    }
    commandLine(
        "cargo",
        "ndk",
        "-t", "arm64-v8a",
        "-t", "armeabi-v7a",
        "-o", layout.projectDirectory.dir("src/main/jniLibs").asFile.absolutePath,
        "build",
        "--release",
        "--lib",
        "--no-default-features",
    )
}

tasks.named("preBuild").configure {
    dependsOn(cargoBuildAndroid)
}
