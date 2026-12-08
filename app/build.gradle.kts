plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "net.tazhome.roccast"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "net.tazhome.roccast"
        minSdk = 29                   // AudioPlaybackCapture needs Android 10
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            // Only ABIs that roc is built for (roc/build-libroc.sh); without this,
            // other libraries' 32-bit x86 code would make the APK install where roc can't run
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // Release signing for the Gitea release workflow (.gitea/workflows/release.yml).
    // Without RELEASE_STORE_FILE (local builds, F-Droid) the release APK is unsigned.
    signingConfigs {
        System.getenv("RELEASE_STORE_FILE")?.let { store ->
            create("release") {
                storeFile = file(store)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// THIRD_PARTY_LICENSES.txt lives at the repo root; ship it in the APK for the Licenses screen
abstract class CopyLicenses : DefaultTask() {
    @get:InputFile abstract val licenses: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun copy() {
        licenses.get().asFile.copyTo(outputDir.file("THIRD_PARTY_LICENSES.txt").get().asFile, overwrite = true)
    }
}
val copyLicenses = tasks.register<CopyLicenses>("copyLicenses") {
    licenses.set(rootProject.layout.projectDirectory.file("THIRD_PARTY_LICENSES.txt"))
}
androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(copyLicenses, CopyLicenses::outputDir) }
}

dependencies {
    // Roc sender: roc-java bindings + libroc built from source (see roc/build-libroc.sh)
    implementation(project(":roc"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
}
