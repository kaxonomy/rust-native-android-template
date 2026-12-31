buildscript {
    val catalog = project.extensions.getByType<VersionCatalogsExtension>().named("libs")
    dependencies {
        // Keep AGP's built-in Kotlin and align its compiler with the AndroidX and Coil metadata.
        classpath(catalog.findLibrary("kotlin-gradle-plugin").get())
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
}

val formatter =
    configurations.create("formatter") {
        isCanBeConsumed = false
        isCanBeResolved = true
        attributes.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.SHADOWED))
    }

dependencies { add(formatter.name, libs.ktfmt) }

val kotlinFiles =
    fileTree(layout.projectDirectory) {
        include("**/*.kt", "**/*.kts")
        exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**")
    }

fun registerKtfmt(name: String, checkOnly: Boolean) {
    tasks.register<JavaExec>(name) {
        group = "formatting"
        description = if (checkOnly) "Check Kotlin formatting." else "Format Kotlin source files."
        classpath = formatter
        workingDir(layout.projectDirectory)
        mainClass.set("com.facebook.ktfmt.cli.Main")
        args("--kotlinlang-style")
        if (checkOnly) args("--dry-run", "--set-exit-if-changed")
        // Use relative file names so ktfmt reports paths that work in any checkout.
        val kotlinRoot = layout.projectDirectory.asFile.toPath()
        argumentProviders.add(
            CommandLineArgumentProvider {
                kotlinFiles.files.map { kotlinRoot.relativize(it.toPath()).toString() }.sorted()
            }
        )
    }
}

registerKtfmt("ktfmtCheck", checkOnly = true)

registerKtfmt("ktfmtFormat", checkOnly = false)
