import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.gradle.api.artifacts.ProjectDependency

plugins {
    id("io.gitlab.arturbosch.detekt") version "1.23.8" apply false
    id("org.jlleitschuh.gradle.ktlint") version "12.2.0"
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val allowedProjectDependencies =
    mapOf(
        ":app" to setOf(":core", ":data", ":engine", ":feature"),
        ":core" to emptySet<String>(),
        ":data" to setOf(":core"),
        ":engine" to setOf(":core"),
        ":feature" to setOf(":core"),
    )
tasks.register("verifyArchitecture") {
    doLast {
        subprojects.forEach { module ->
            val allowed = allowedProjectDependencies.getValue(module.path)
            module.configurations.forEach { configuration ->
                configuration.dependencies.withType(ProjectDependency::class.java).forEach { dependency ->
                    // AGP adds self references to resolve a variant's own artifacts.
                    check(dependency.path == module.path || dependency.path in allowed) {
                        "Forbidden dependency: ${module.path} -> ${dependency.path} (${configuration.name})"
                    }
                }
            }
        }
    }
}

subprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    extensions.configure<DetektExtension> {
        source.setFrom(files("src"))
    }
}
