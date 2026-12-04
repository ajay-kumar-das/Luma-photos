import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val aiProbes =
    mapOf(
        "aiRuntime" to emptyList(),
        "aiOcr" to listOf("ocr"),
        "aiDetection" to listOf("detection"),
        "aiEmbedding" to listOf("embedding"),
        "aiLabels" to listOf("labels"),
        "aiCombined" to listOf("ocr", "detection", "embedding", "labels"),
    )
val aiEmulator = providers.gradleProperty("aiEmulator").map(String::toBoolean).getOrElse(false)

android {
    namespace = "com.luma.photos"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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

    aiProbes.forEach { (variant, modelSets) ->
        productFlavors.create(variant) {
            dimension = "baseline"
            applicationIdSuffix = "." + variant.lowercase()
            proguardFile("ai-probe-r8.pro")
            resValue("string", "luma_ai_models", modelSets.joinToString(","))
        }
        sourceSets.named(variant) {
            java.srcDir("src/aiProbe/kotlin")
            manifest.srcFile("src/aiProbe/AndroidManifest.xml")
            assets.srcDir("src/aiProbe/assets")
            modelSets.forEach { assets.srcDir("src/aiProbe/model-sets/$it") }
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
            include(if (aiEmulator) "x86_64" else "arm64-v8a")
            isUniversalApk = false
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants(selector().all()) { variant ->
        if (variant.productFlavors.any { (_, name) -> name in aiProbes }) {
            variant.packaging.jniLibs.useLegacyPackaging
                .set(true)
        }
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
    "baselineImplementation"(project(":data"))
    implementation(project(":engine"))
    "baselineImplementation"(project(":feature"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    "baselineImplementation"(libs.paging.runtime)
    "baselineImplementation"(platform(libs.compose.bom))
    "baselineImplementation"(libs.compose.material3)
    "baselineImplementation"(libs.lifecycle.runtime.compose)
    "baselineImplementation"(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    "coilProbeImplementation"(libs.coil.core)
    aiProbes.keys.forEach { add("${it}Implementation", libs.onnx.android) }
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.room.runtime)
    debugImplementation(libs.compose.test.manifest)
    testImplementation(libs.junit)
}

tasks.register("verifyAiRuntime") {
    doLast {
        val runtime = configurations.detachedConfiguration(dependencies.create(libs.onnx.android.get()))
        runtime.isTransitive = false
        val artifact = runtime.singleFile
        val sha256 = MessageDigest.getInstance("SHA-256")
        DigestInputStream(artifact.inputStream(), sha256).use { it.transferTo(OutputStream.nullOutputStream()) }
        val actual = HexFormat.of().formatHex(sha256.digest())
        check(actual == "82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827") {
            "Unexpected Microsoft ONNX Runtime Android AAR checksum: $actual"
        }
    }
}
