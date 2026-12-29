/*
 * SPDX-FileCopyrightText: 2025 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")
rootProject.name = "NewPipe"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
        maven(url = "https://repo.clojars.org")
    }
}
include(":app") // androidApp
include(":desktopApp")
include("shared")

// Use the same extractor revision for the APK and the offline integration suite.
// The fork CI checks it out inside the workspace. Local builds may use a sibling clone.
val extractorPath = if (file("NewPipeExtractor").isDirectory) "NewPipeExtractor" else "../NewPipeExtractor"
if (file(extractorPath).isDirectory) {
    includeBuild(extractorPath) {
        dependencySubstitution {
            substitute(module("com.github.MrDuRadis:NewPipeExtractor")).using(project(":extractor"))
        }
    }
}
