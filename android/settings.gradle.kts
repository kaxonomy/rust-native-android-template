import org.tomlj.Toml

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.tomlj:tomlj:2.2.0") }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

val templateFile = layout.settingsDirectory.file("../config/template.toml")
val template = Toml.parse(providers.fileContents(templateFile).asText.get())

require(!template.hasErrors()) {
    "Invalid config/template.toml: ${template.errors().joinToString()}"
}

fun stringSetting(key: String): String =
    requireNotNull(template.getString(key)?.takeIf(String::isNotBlank)) {
        "Set a non-empty '$key' in config/template.toml."
    }

val projectName = stringSetting("project")
val appPackage = stringSetting("package")
val appName = stringSetting("name")
val appVersion = stringSetting("version")
val appVersionCode = template.getLong("version_code") { 0L }

require(appVersionCode in 1..2_100_000_000L) {
    "Set 'version_code' to an integer from 1 to 2100000000 in config/template.toml."
}

require(template.contains("demo")) { "Set 'demo' in config/template.toml." }

val demo = template.getBoolean("demo") { false }
val preset = providers.gradleProperty("preset").orElse(stringSetting("preset")).get()

require(projectName.matches(Regex("[A-Za-z][A-Za-z0-9_-]*"))) { "Invalid Gradle project name." }

require(appPackage.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+"))) {
    "Use an Android package with at least two lowercase identifiers in config/template.toml."
}

val defaultsFile = layout.settingsDirectory.file("../config/defaults.toml")
val defaults = Toml.parse(providers.fileContents(defaultsFile).asText.get())

require(!defaults.hasErrors()) {
    "Invalid config/defaults.toml: ${defaults.errors().joinToString()}"
}

val knownModules = listOf("storage", "images", "network", "links", "notifications")
val profiles = defaults.getTableOrEmpty("profiles")

require(preset in profiles.keySet()) { "Choose minimal, standard, or full for the Android preset." }

val profile = requireNotNull(profiles.getArray(preset)).toList()
val overrides = template.getTableOrEmpty("modules")

require((profile + overrides.keySet()).all { it in knownModules }) {
    "Unknown module. Choose from ${knownModules.joinToString()}."
}

val modules = knownModules.filter { name ->
    providers.gradleProperty(name).orNull?.toBooleanStrict()
        ?: overrides.getBoolean(name) { name in profile }
}

rootProject.name = projectName

include(":app", ":renderer", ":platform", ":macrobenchmark")

val imageDependencies =
    when {
        "images" !in modules -> "no-images"
        "network" in modules -> "remote-images"
        else -> "local-images"
    }

val templateProperties =
    mapOf(
        "templatePackage" to appPackage,
        "templateName" to appName,
        "templateVersion" to appVersion,
        "templateVersionCode" to appVersionCode.toInt(),
        "templateModules" to modules.joinToString(","),
        "templateImageDependencies" to imageDependencies,
        "templateDemo" to demo,
    )

gradle.lifecycle.beforeProject(SetTemplateProperties(templateProperties))

class SetTemplateProperties(private val values: Map<String, Any>) : IsolatedAction<Project> {
    override fun execute(project: Project) {
        values.forEach { (name, value) -> project.extensions.extraProperties.set(name, value) }
    }
}
