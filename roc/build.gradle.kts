// roc-java 0.2.1 bindings (MIT, see LICENSE-roc-java) built from source against
// libroc.so from roc/build-libroc.sh, with NDK r28+ so every .so is 16 KB aligned.
plugins {
    id("com.android.library")
}

val rocBaseDir = layout.projectDirectory.dir("libroc").asFile

android {
    namespace = "org.rocstreaming.roctoolkit"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 29
        ndk {
            // Only ABIs that build-libroc.sh produced
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
                .filter { File(rocBaseDir, "lib/$it/libroc.so").exists() }
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DROC_BASE_DIR=$rocBaseDir", "-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    sourceSets {
        getByName("main") {
            // Package libroc.so alongside libroc_jni.so
            jniLibs.directories.add(File(rocBaseDir, "lib").path)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
