pluginManagement {
    repositories {
        maven("https://maven.neoforged.net/releases")
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "realty"

// -----------------------------------------------------------------------------
// NEOFORGE PORT — resolve the ParadauxIO API artifacts from the economy fork's
// projects instead of repo.paradaux.io. Substitution is by coordinates only,
// so upstream version bumps in build files merge cleanly and keep working.
//
// Realty normally lives inside the economy superproject, so ".." is the
// economy root. Building from a standalone clone? Pass
// -Phibernia.economyDir=/path/to/hibernia-economy.
// -----------------------------------------------------------------------------
val economyDir = providers.gradleProperty("hibernia.economyDir").orNull ?: ".."
includeBuild(economyDir) {
    dependencySubstitution {
        substitute(module("io.paradaux:treasury")).using(project(":treasury"))
        substitute(module("io.paradaux:treasury-api")).using(project(":treasury:treasury-api"))
        substitute(module("io.paradaux:business-api")).using(project(":business:business-api"))
    }
}

include("realty-backend-api")
include("realty-backend")
include("realty-neoforge")
include("realty-web:realty-rest")
include("realty-web:realty-explorer")
include("realty-web:realty-web-dist")
// Paper modules remain in Git as the reference for future platform changes.
