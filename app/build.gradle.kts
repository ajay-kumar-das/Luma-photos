plugins { id("com.android.application"); kotlin("android"); id("org.jetbrains.kotlin.plugin.compose") }
android { namespace = "com.luma.photos"; compileSdk = 35
 defaultConfig { applicationId = "com.luma.photos"; minSdk = 29; targetSdk = 35; versionCode = 1; versionName = "0.1.0" }
 buildTypes { release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) } }
 buildFeatures { compose = true }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }
dependencies { implementation(project(":feature")); implementation(project(":data")); implementation(project(":engine")); implementation(project(":core")); implementation("androidx.activity:activity-compose:1.10.1"); implementation(platform("androidx.compose:compose-bom:2025.04.01")); implementation("androidx.compose.foundation:foundation") }

dependencies { implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1") }
