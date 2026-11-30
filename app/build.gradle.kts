plugins {
    id("com.android.application")
}

val releaseVersion = providers.gradleProperty("releaseVersion").orElse("0.1.7").get()
require(Regex("(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})").matches(releaseVersion)) {
    "releaseVersion must be X.Y.Z with each component between 0 and 999 and no leading zeroes."
}
val (major, minor, patch) = releaseVersion.split('.').map(String::toInt)

android {
    namespace = "com.sasakiy84.beryfreader"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.sasakiy84.beryfreader"
        minSdk = 36
        targetSdk = 36
        versionCode = major * 1_000_000 + minor * 1_000 + patch
        versionName = releaseVersion
    }

    buildTypes {
        debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }
        release { ndk { abiFilters += "arm64-v8a" } }
    }

    androidResources { noCompress += "onnx" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.33.0")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}
