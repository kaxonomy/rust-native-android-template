plugins { alias(libs.plugins.android.library) }

val imageDependencies = extra["templateImageDependencies"] as String
val images = imageDependencies != "no-images"
val remoteImages = imageDependencies == "remote-images"

android {
    namespace = "dev.rustnative.renderer"
    compileSdk {
        version =
            release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.sdkPlatform.get().substringAfterLast('.').toInt()
            }
    }
    buildToolsVersion = libs.versions.buildTools.get()
    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("boolean", "ALLOW_NETWORK_IMAGES", remoteImages.toString())
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.named("main") {
        kotlin.directories += if (!images) "src/noImages/kotlin" else "src/images/kotlin"
    }
    sourceSets.named("test") { resources.srcDir("../../tests/fixtures") }
}

dependencies {
    api(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.drawerlayout)
    api(project(":platform"))
    implementation(libs.androidx.recyclerview)
    implementation(libs.material)
    if (images) implementation(libs.coil)
    if (remoteImages) implementation(libs.coil.network)
    testImplementation(libs.junit)
}
