plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.plugin.publish)
    `java-gradle-plugin`
}

// Share Kotlin's plugin classloader for JVM fixtures while keeping source-only fixtures independent.
val kotlinTestKitClasspath = configurations.resolvable("kotlinTestKitClasspath") {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(GradlePluginApiVersion.GRADLE_PLUGIN_API_VERSION_ATTRIBUTE, objects.named(gradle.gradleVersion))
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 17)
    }
}

dependencies {
    compileOnly(libs.android.gradle.api)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.detekt.gradle.plugin)
    // detekt's Gradle plugin references Kotlin source sets even in projects that do not apply KGP.
    runtimeOnly(libs.detekt.kotlin.gradle.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(gradleTestKit())
    add(kotlinTestKitClasspath.name, libs.kotlin.gradle.plugin)
}

gradlePlugin {
    website = "https://github.com/rotemmiz/compose-doctor"
    vcsUrl = "https://github.com/rotemmiz/compose-doctor"
    plugins {
        create("composeDoctor") {
            id = "dev.composedoctor"
            implementationClass = "dev.composedoctor.plugin.ComposeDoctorPlugin"
            displayName = "compose-doctor"
            description = "Deterministic 0-100 health score and agent fix-loop for Jetpack " +
                "Compose, wrapping detekt + compose-rules."
            tags = listOf(
                "android",
                "compose",
                "jetpack-compose",
                "detekt",
                "static-analysis",
                "code-quality",
            )
        }
    }
}

tasks.test {
    useJUnitPlatform()
    inputs.files(kotlinTestKitClasspath)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-DcomposeDoctor.test.kotlinClasspath=${kotlinTestKitClasspath.get().asPath}")
    })
}

kotlin {
    jvmToolchain(17)
}

// Add license + developer metadata to the published POM (plugin-publish generates the rest).
afterEvaluate {
    publishing {
        publications.withType<org.gradle.api.publish.maven.MavenPublication>().configureEach {
            pom {
                licenses {
                    license {
                        name = "MIT"
                        url = "https://opensource.org/licenses/MIT"
                    }
                }
                developers {
                    developer {
                        id = "rotemmiz"
                        name = "Rotem Meidan"
                    }
                }
            }
        }
    }
}
