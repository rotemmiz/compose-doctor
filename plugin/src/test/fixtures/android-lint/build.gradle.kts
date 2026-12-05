import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application") version "9.3.3"
    id("dev.composedoctor")
}

android {
    namespace = "dev.composedoctor.lintfixture"
    compileSdk = 36
    defaultConfig {
        minSdk = 23
        targetSdk = 36
    }
    lint { checkOnly.add("ContentDescription") }
}

composeDoctor { autoConfigureDetekt.set(providers.gradleProperty("composeDoctorTestDetekt").isPresent) }

androidComponents.onVariants(androidComponents.selector().withName("debug")) { variant ->
    composeDoctor.androidLintReports.from(variant.artifacts.get(SingleArtifact.LINT_SARIF_REPORT))
}
