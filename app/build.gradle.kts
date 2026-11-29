plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.luma.photos"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.luma.photos"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    flavorDimensions += "baseline"
    productFlavors {
        create("baseline") {
            dimension = "baseline"
        }
        create("nativeProbe") {
            dimension = "baseline"
            applicationIdSuffix = ".nativeprobe"
        }
        create("coilProbe") {
            dimension = "baseline"
            applicationIdSuffix = ".coilprobe"
        }
    }
    listOf("nativeProbe", "coilProbe").forEach { variant ->
        productFlavors.named(variant) {
            versionCode = 3
            versionName = "0.1.2"
        }
        sourceSets.named(variant) {
            java.srcDir("src/probe/kotlin")
            assets.srcDir("src/probe/assets")
            manifest.srcFile("src/probe/AndroidManifest.xml")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":engine"))
    implementation(project(":feature"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.coroutines.android)
    "coilProbeImplementation"(libs.coil.core)
    testImplementation(libs.junit)
}
