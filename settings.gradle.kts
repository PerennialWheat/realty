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
        substitute(module("io.paradaux:treasury-api")).using(project(":treasury:treasury-api"))
        substitute(module("io.paradaux:business-api")).using(project(":business:business-api"))
    }
}

include("realty-backend-api")
include("realty-backend")
include("realty-paper-api")
include("realty-paper")
include("realty-web:realty-rest")
include("realty-web:realty-explorer")
include("realty-web:realty-web-dist")
// Excluded from the build: it does not compile against the current AreaShop
// dependency (ImportJob cannot access ReplacementProvider). The source is left in
// the tree; re-enable this line once that dependency is sorted out.
// include("realty-areashop-importer")
include("realty-paper-plan-extension")
include("realty-paper-adapters:chat-adapter")
include("realty-paper-adapters:essentials-adapter")
include("realty-paper-adapters:player-notifications-adapter")
include("realty-paper-adapters:query-service")
// Live-server tests: a test-only companion plugin and the plugwright specs. Never shipped.
include("realty-paper-e2e")
