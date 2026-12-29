// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    id("com.android.library") version libs.versions.agp.get()
}

android {
    namespace = "org.schabi.newpipe.sabr.integration"
    compileSdk = 37
    defaultConfig {
        minSdk = 23
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        getByName("main") {
            java.srcDir("../app/src/main/java/org/schabi/newpipe/player/datasource/sabr")
            java.srcDir("../app/src/main/java/org/schabi/newpipe/player/stream")
            java.srcDir("../app/src/main/java/org/schabi/newpipe/extractor")
        }
        getByName("test") {
            java.srcDir("../app/src/test/java/org/schabi/newpipe/player/datasource/sabr")
        }
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "failed", "skipped")
    }
}

dependencies {
    compileOnly("androidx.annotation:annotation:1.9.1")
    implementation(libs.newpipe.extractor)
    implementation(libs.google.exoplayer.core)
    implementation(libs.google.exoplayer.datasource)
    implementation(libs.google.protobuf.lite)
    implementation(libs.squareup.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
}
