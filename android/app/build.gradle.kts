import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Release signing details live in keystore.properties, which is NOT in version control.
// Create it from keystore.properties.example. If it's absent, release builds fall back
// to the debug key so the build still works locally - but Play will reject that, so the
// real key is required before you upload anything.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = keystoreProps.getProperty("storeFile") != null

android {
    namespace = "com.oabsh.xrayclient"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.oabsh.xrayclient"
        minSdk = 24
        targetSdk = 36
        // Bump versionCode on EVERY build you publish. Android uses it to decide whether
        // an install is an update; shipping two different APKs with the same code leaves
        // the package installer unable to tell them apart.
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // libgojni.so is ~34 MB per ABI. Ship only what we actually run on:
        // arm64-v8a for real phones, x86_64 for the emulator. Cuts the APK roughly in half.
        // Drop armeabi-v7a/x86 unless you need to support very old 32-bit devices.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 on. See proguard-rules.pro - the libv2ray keeps are load-bearing;
            // without them the release build compiles and then crashes on Connect.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                // Lets us build and test a minified release locally. NOT uploadable.
                signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // Xray-core, prebuilt from 2dust/AndroidLibXrayLite v26.7.19.
    // Ships jni/{arm64-v8a,armeabi-v7a,x86,x86_64} plus geoip.dat/geosite.dat as assets.
    implementation(files("libs/libv2ray.aar"))

    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}