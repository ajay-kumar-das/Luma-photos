plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val allowedProjectDependencies = mapOf(
    ":app" to setOf(":core", ":data", ":engine", ":feature"),
    ":core" to emptySet<String>(),
    ":data" to setOf(":core"),
    ":engine" to setOf(":core"),
    ":feature" to setOf(":core")
)
tasks.register("verifyArchitecture") {
    doLast {
        subprojects.forEach { module ->
            val allowed = allowedProjectDependencies.getValue(module.path)
            module.configurations.forEach { configuration ->
                configuration.dependencies.withType(org.gradle.api.artifacts.ProjectDependency::class.java).forEach { dependency ->
                    check(dependency.dependencyProject.path in allowed) {
                        "Forbidden dependency: ${module.path} -> ${dependency.dependencyProject.path}"
                    }
                }
            }
        }
    }
}
