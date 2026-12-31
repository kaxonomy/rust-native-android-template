plugins { alias(libs.plugins.android.test) }

val templatePackage = extra["templatePackage"] as String
val templateDemo = extra["templateDemo"] as Boolean

configurations.configureEach {
    if (name == "benchmarkRuntimeClasspath") resolutionStrategy.activateDependencyLocking()
}

android {
    namespace = "dev.rustnative.macrobenchmark"
    compileSdk {
        version =
            release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.sdkPlatform.get().substringAfterLast('.').toInt()
            }
    }
    buildToolsVersion = libs.versions.buildTools.get()
    targetProjectPath = ":app"
    // Run the test APK separately so it can stop and relaunch the profiled process.
    experimentalProperties["android.experimental.self-instrumenting"] = true

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "TARGET_PACKAGE", "\"$templatePackage.benchmark\"")
        buildConfigField("boolean", "DEMO", templateDemo.toString())
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        create("benchmark") {
            initWith(getByName("debug"))
            matchingFallbacks += "release"
        }
    }
}

androidComponents {
    beforeVariants { variant -> variant.enable = variant.buildType == "benchmark" }
}

dependencies {
    implementation(libs.androidx.benchmark.macro)
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
}
