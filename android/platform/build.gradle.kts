plugins { alias(libs.plugins.android.library) }

val connectivity = extra["templatePreset"] == "full"
val notifications =
    providers.gradleProperty("notifications").orElse("false").get().toBooleanStrict()

android {
    namespace = "dev.rustnative.platform"
    compileSdk {
        version =
            release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.sdkPlatform.get().substringAfterLast('.').toInt()
            }
    }
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    sourceSets.named("main") {
        kotlin.directories +=
            if (connectivity) "src/connectivity/kotlin" else "src/noConnectivity/kotlin"
        kotlin.directories +=
            if (notifications) "src/notifications/kotlin" else "src/noNotifications/kotlin"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents.onVariants { variant ->
    if (connectivity)
        variant.sources.manifests.addStaticManifestFile("src/connectivity/AndroidManifest.xml")
    if (notifications)
        variant.sources.manifests.addStaticManifestFile("src/notifications/AndroidManifest.xml")
}

dependencies {
    implementation(libs.androidx.activity)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
