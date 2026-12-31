import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

plugins { alias(libs.plugins.android.application) }

val templatePackage = extra["templatePackage"] as String
val templateName = extra["templateName"] as String
val templateVersion = extra["templateVersion"] as String
val templateVersionCode = extra["templateVersionCode"] as Int
val modules = (extra["templateModules"] as String).split(',').filter(String::isNotEmpty)
val templateDemo = extra["templateDemo"] as Boolean
val imageDependencies = extra["templateImageDependencies"] as String

// Lock the resolved graph shipped in each APK, including the renderer and platform libraries.
dependencyLocking {
    lockFile.set(layout.projectDirectory.file("gradle-$imageDependencies.lockfile"))
}

val packagedClasspaths =
    setOf(
        "debugRuntimeClasspath",
        "releaseRuntimeClasspath",
        "benchmarkRuntimeClasspath",
        "debugAndroidTestRuntimeClasspath",
    )

configurations.configureEach {
    if (name in packagedClasspaths) resolutionStrategy.activateDependencyLocking()
}

val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val selectedAbis =
    providers.gradleProperty("abis").orNull?.split(',')?.map(String::trim)?.distinct()
        ?: supportedAbis

require(selectedAbis.all { it in supportedAbis }) {
    "Set -Pabis to a comma-separated list of ${supportedAbis.joinToString()}."
}

val androidMinSdk = libs.versions.minSdk.get().toInt()

val signingEnvironment =
    listOf(
            "ANDROID_KEYSTORE_PATH",
            "ANDROID_KEYSTORE_PASSWORD",
            "ANDROID_KEY_ALIAS",
            "ANDROID_KEY_PASSWORD",
        )
        .associateWith { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }
val hasReleaseSigning = signingEnvironment.values.any { it != null }

if (hasReleaseSigning) {
    val missing = signingEnvironment.filterValues { it == null }.keys
    require(missing.isEmpty()) {
        "Set all release signing variables. Missing ${missing.joinToString()}."
    }
}

android {
    namespace = templatePackage
    compileSdk {
        version =
            release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.sdkPlatform.get().substringAfterLast('.').toInt()
            }
    }
    buildToolsVersion = libs.versions.buildTools.get()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = templatePackage
        minSdk = androidMinSdk
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = templateVersionCode
        versionName = templateVersion
        buildConfigField("String", "MODULES", "\"${(listOf("core") + modules).joinToString(",")}\"")
        buildConfigField("boolean", "LINKS", ("links" in modules).toString())
        buildConfigField("boolean", "NETWORK", ("network" in modules).toString())
        buildConfigField("boolean", "DEMO", templateDemo.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.addAll(selectedAbis) }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    val releaseSigning =
        if (hasReleaseSigning) {
            signingConfigs.create("release") {
                storeFile =
                    rootProject.file(requireNotNull(signingEnvironment["ANDROID_KEYSTORE_PATH"]))
                storePassword = signingEnvironment["ANDROID_KEYSTORE_PASSWORD"]
                keyAlias = signingEnvironment["ANDROID_KEY_ALIAS"]
                keyPassword = signingEnvironment["ANDROID_KEY_PASSWORD"]
            }
        } else {
            null
        }
    buildTypes {
        val production =
            getByName("release") {
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro",
                )
                signingConfig = releaseSigning
                ndk { debugSymbolLevel = "FULL" }
            }
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        create("benchmark") {
            initWith(production)
            matchingFallbacks += "release"
            applicationIdSuffix = ".benchmark"
            versionNameSuffix = "-benchmark"
            isDebuggable = false
            isProfileable = true
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    implementation(project(":renderer"))
    implementation(project(":platform"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.recyclerview)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.espresso.accessibility)
}

val repository = layout.projectDirectory.dir("../..")
val rustInputs =
    fileTree(repository) {
        include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", ".cargo/**", "rust/**")
        include("LICENSE", "NOTICE", "docs/licenses/*.txt")
        exclude("rust/**/target/**")
    }
val rustEnvironment =
    providers
        .environmentVariablesPrefixedBy("RUST")
        .zip(providers.environmentVariablesPrefixedBy("CARGO_PROFILE_")) { rust, profiles ->
            rust + profiles
        }
        .zip(providers.environmentVariablesPrefixedBy("CARGO_TARGET_")) { flags, targets ->
            (flags + targets).filterKeys(BuildRustLibrary.Companion::isSafeEnvironmentKey)
        }

androidComponents {
    val ndk = sdkComponents.ndkDirectory
    val cargoNdkPin = libs.versions.cargoNdk
    onVariants { variant ->
        val variantName = variant.name
        val taskSuffix = variantName.replaceFirstChar(Char::uppercaseChar)
        val debug = variant.buildType == "debug"
        val nativeTask =
            tasks.register<BuildRustLibrary>("build${taskSuffix}Rust") {
                group = "build"
                description = "Compile the Rust bridge for the $variantName Android variant."
                workspace.set(repository)
                sources.from(rustInputs)
                buildAbis.set(selectedAbis)
                apiLevel.set(androidMinSdk)
                features.set(
                    buildList {
                        add("minimal")
                        if ("network" in modules) add("network")
                        if ("storage" in modules) add("storage")
                        if (templateDemo) add("demo")
                    }
                )
                releaseProfile.set(!debug)
                cargoNdkVersion.set(cargoNdkPin)
                compilerEnvironment.set(rustEnvironment)
                ndkDirectory.set(ndk)
                ndkProperties.set(ndk.map { it.file("source.properties") })
                cargoTargetDirectory.set(
                    layout.buildDirectory.dir("intermediates/cargo/$variantName")
                )
            }
        checkNotNull(variant.sources.jniLibs)
            .addGeneratedSourceDirectory(nativeTask, BuildRustLibrary::outputDirectory)
        if (debug) variant.packaging.jniLibs.keepDebugSymbols.add("**/libnative_bridge.so")

        val labelTask =
            tasks.register<WriteAppName>("write${taskSuffix}AppName") { appName.set(templateName) }
        checkNotNull(variant.sources.res)
            .addGeneratedSourceDirectory(labelTask, WriteAppName::outputDirectory)
        if ("links" in modules) {
            variant.sources.manifests.addStaticManifestFile("src/links/AndroidManifest.xml")
        }
    }
}

@DisableCachingByDefault(
    because = "Native artifacts depend on the local Rust and Android toolchains."
)
abstract class BuildRustLibrary : DefaultTask() {
    companion object {
        private val credentialName =
            Regex("token|password|secret|credential|(^|_)key(_|$)", RegexOption.IGNORE_CASE)

        fun isSafeEnvironmentKey(name: String): Boolean = !credentialName.containsMatchIn(name)
    }

    @get:Internal abstract val workspace: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input abstract val buildAbis: ListProperty<String>
    @get:Input abstract val apiLevel: Property<Int>
    @get:Input abstract val features: ListProperty<String>
    @get:Input abstract val releaseProfile: Property<Boolean>
    @get:Input abstract val cargoNdkVersion: Property<String>
    @get:Input abstract val compilerEnvironment: MapProperty<String, String>
    @get:Internal abstract val ndkDirectory: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val ndkProperties: RegularFileProperty

    @get:LocalState abstract val cargoTargetDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @get:Inject abstract val execOperations: ExecOperations
    @get:Inject abstract val fileSystem: FileSystemOperations

    @TaskAction
    fun compile() {
        val root = workspace.get()
        val pinnedVersion = cargoNdkVersion.get()
        val versionOutput = ByteArrayOutputStream()
        execOperations.exec {
            commandLine("cargo", "ndk", "--version")
            workingDir(root.asFile)
            setEnvironment(environment.filterKeys(::isSafeEnvironmentKey))
            standardOutput = versionOutput
        }
        check(versionOutput.toString(Charsets.UTF_8).trim() == "cargo-ndk $pinnedVersion") {
            "Install the pinned tool with cargo install cargo-ndk --version $pinnedVersion --locked."
        }

        val staged = temporaryDir.resolve("jniLibs")
        fileSystem.delete { delete(staged) }
        execOperations.exec {
            val arguments = buildList {
                addAll(
                    listOf(
                        "cargo",
                        "ndk",
                        "-P",
                        apiLevel.get().toString(),
                        "-o",
                        staged.absolutePath,
                    )
                )
                buildAbis.get().forEach { addAll(listOf("-t", it)) }
                addAll(
                    listOf(
                        "build",
                        "--manifest-path",
                        root.file("rust/bridge/Cargo.toml").asFile.absolutePath,
                    )
                )
                addAll(
                    listOf(
                        "--locked",
                        "--no-default-features",
                        "--features",
                        features.get().joinToString(","),
                    )
                )
                if (releaseProfile.get()) add("--release")
            }
            commandLine(arguments)
            workingDir(root.asFile)
            setEnvironment(environment.filterKeys(::isSafeEnvironmentKey))
            environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
            environment("CARGO_TARGET_DIR", cargoTargetDirectory.get().asFile.absolutePath)
        }
        for (abi in buildAbis.get()) {
            check(staged.resolve("$abi/libnative_bridge.so").isFile) {
                "Cargo did not produce libnative_bridge.so for $abi."
            }
        }
        fileSystem.sync {
            from(staged)
            into(outputDirectory)
        }
    }
}

@DisableCachingByDefault(because = "Generating the small XML file is cheaper than caching it.")
abstract class WriteAppName : DefaultTask() {
    @get:Input abstract val appName: Property<String>
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun write() {
        val literal =
            appName
                .get()
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\t", "\\t")
                .replace("\r", "\\u000d")
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
        val file = outputDirectory.file("values/template_app_name.xml").get().asFile
        file.parentFile.mkdirs()
        file.writeText(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<resources><string name=\"app_name\" formatted=\"false\">\"$literal\"</string></resources>\n"
        )
    }
}
