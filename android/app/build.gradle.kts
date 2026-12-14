plugins {
    id("com.android.application")
}

// The ppc/ directory (C++ generated from the user's own main.dol) is passed in by CI:
//   gradle -PshPpcDir=/abs/path/to/ppc assembleDebug
val shPpcDir: String = (project.findProperty("shPpcDir") as String?)
    ?: throw GradleException("Pass -PshPpcDir=<path to recompiled ppc/ directory>")

// A fixed signing key (from CI secrets) lets a new build install over the old one without
// uninstalling. Without it the debug key is used, which changes on every CI run.
val ciKeystore: String? = System.getenv("SH_KEYSTORE_FILE")

android {
    namespace = "com.heroesrecomp.sonicheroes"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.heroesrecomp.sonicheroes"
        minSdk = 29            // Android 10: Vulkan 1.1 and AHardwareBuffer
        targetSdk = 35
        versionCode = 1
        versionName = "0.9.5"

        ndk {
            abiFilters += listOf("arm64-v8a")   // Dawn prebuilt is aarch64 only
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DSH_PPC_DIR=$shPpcDir",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    signingConfigs {
        if (ciKeystore != null) {
            create("ci") {
                storeFile = file(ciKeystore)
                storePassword = System.getenv("SH_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SH_KEY_ALIAS")
                keyPassword = System.getenv("SH_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (ciKeystore != null)
                signingConfig = signingConfigs.getByName("ci")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}
