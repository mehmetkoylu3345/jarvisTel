plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.jarvis.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.jarvis.app"
        minSdk = 26
        targetSdk = 34
        // GitHub Actions her derlemede numarayı artırır; böylece yeni APK eskisinin üstüne kurulabilir.
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = 100 + run
        versionName = "2.$run"
        // Yalnızca 64 bit (arm64) telefonlar: APK yaklaşık yarıya iner.
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        create("mem") {
            val ks = System.getenv("MEM_KEYSTORE_FILE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storeType = "pkcs12"
                storePassword = System.getenv("MEM_KS_PASS")
                keyAlias = "mem"
                keyPassword = System.getenv("MEM_KS_PASS")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (System.getenv("MEM_KEYSTORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("mem")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
