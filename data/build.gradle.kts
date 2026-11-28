plugins { id("com.android.library"); kotlin("android") }
android { namespace = "com.luma.photos.data"; compileSdk = 35; defaultConfig { minSdk = 29 }; compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 } }
kotlin { jvmToolchain(17) }
dependencies { implementation(project(":core")) ; implementation(project(":engine")) }

dependencies { implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1") }
