plugins {
    alias(libs.plugins.kover)
    alias(libs.plugins.kotlin.jvm)
}
kotlin { jvmToolchain(17) }
dependencies { testImplementation(libs.junit) }

kover { reports { total { verify { rule { minBound(90) } } } } }
