// SPDX-License-Identifier: GPL-3.0-or-later
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "sabr-integration"

// Use the same extractor as the Android build.
includeBuild("../../NewPipeExtractor") {
    dependencySubstitution {
        substitute(module("com.github.MrDuRadis:NewPipeExtractor")).using(project(":extractor"))
    }
}
