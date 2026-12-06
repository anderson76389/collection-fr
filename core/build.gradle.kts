plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)

    alias(kei.plugins.android.base)
    alias(kei.plugins.spotless)
}

android {
    namespace = "keiyoushi.core"

    buildFeatures {
        resValues = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    compileOnly(libs.bundles.common)
    if (providers.gradleProperty("collectionFr.useArchivedApi").orNull == "true") {
        compileOnly(libs.tachiyomi.lib.v16)
        testImplementation(libs.tachiyomi.lib.v16)
    } else {
        compileOnly(project(":stub:v16"))
        testImplementation(project(":stub:v16"))
    }

    testImplementation(libs.bundles.common)
    testImplementation(libs.junit)
}
