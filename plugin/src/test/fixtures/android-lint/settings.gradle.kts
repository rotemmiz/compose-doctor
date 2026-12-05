pluginManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("composeDoctorTestRepository").get()) }
        google()
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        id("dev.composedoctor") version providers.gradleProperty("composeDoctorTestVersion").get()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "compose-doctor-android-lint-fixture"
