plugins {
    java
    checkstyle
}

group = "io.github.md5sha256"

// The release workflow passes -PreleaseVersion=<tag without its leading v>, so the
// git tag is the single source of truth for a published build and no bump commit is
// needed to cut one. The literal below is the default every local and CI build uses.
//
// Deliberately not named "version": Gradle already defines a project property by that
// name, so -Pversion behaves differently depending on whether a build script assigns
// it -- a trap that would surface as a wrongly-named release asset rather than an
// error. A distinct name has no such ambiguity.
version = (findProperty("releaseVersion") ?: "2.7.1-SNAPSHOT").toString()

val targetJavaVersion = 21

java.toolchain.languageVersion.set(JavaLanguageVersion.of(targetJavaVersion))

repositories {
    mavenCentral()
}

// Import hygiene: unused, redundant and star imports, and import order. The rules and the
// expected layout are in config/checkstyle/checkstyle.xml. `check`, and so `build`, runs
// checkstyleMain and checkstyleTest and fails on any violation.
checkstyle {
    toolVersion = "14.5.0"
    configFile = rootProject.file("config/checkstyle/checkstyle.xml")
    maxWarnings = 0
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks {
    test {
        useJUnitPlatform()
        // CI keeps no test report, so its log must say why a test failed.
        testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }

    withType(JavaCompile::class) {
        options.release.set(targetJavaVersion)
        options.encoding = "UTF-8"
        options.isFork = true
        options.isDeprecation = true
    }
}
