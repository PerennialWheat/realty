import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

// NeoForge port of Realty: platform-neutral backend (MyBatis + MariaDB + Configurate)
// plus a NeoForge command/WorldGuard/Treasury glue layer. Java 21 only (the server runs 21).
plugins {
    `java-library`
    id("net.neoforged.moddev") version "2.0.147"
    id("com.gradleup.shadow")
}

group = "io.github.md5sha256"
version = "1.0.0-neoforge"

description = "Realty (NeoForge port)"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

repositories {
    mavenCentral()
    maven { url = uri("https://cursemaven.com") }
}

neoForge {
    version = "21.1.268"
}

// Compile only reviewed portable sources. Report upstream moves at configuration time.
val sharedSources = providers.fileContents(layout.projectDirectory.file("shared-sources.txt"))
    .asText.get().lineSequence().filter { it.isNotBlank() }.toList()
for (path in sharedSources) {
    require(rootProject.file(path).isFile) { "Missing shared Realty source: $path" }
}
for (module in listOf("realty-paper", "realty-paper-api")) {
    val prefix = "$module/src/main/java/"
    val shared = objects.sourceDirectorySet("shared-$module", "Shared sources from $module")
    shared.srcDir(rootProject.file(prefix))
    shared.include(sharedSources.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) })
    sourceSets.main.get().java.source(shared)
}

tasks.processResources {
    from("../realty-paper/src/main/resources") {
        include("fees.yml", "profiles.yml", "region-tags.yml", "settings.yml", "taxes.yml")
    }
    from("../realty-paper-adapters/query-service/src/main/resources/config.yml") {
        rename("config.yml", "query-service.yml")
    }
}

// Keep the platform-independent upstream cache tests alongside the shared implementation.
val signCacheTests = objects.sourceDirectorySet("signCacheTests", "Paper sign cache tests")
signCacheTests.srcDir("../realty-paper-api/src/test/java")
signCacheTests.include("io/github/md5sha256/realty/api/SignCacheTest.java")
sourceSets.test.get().java.source(signCacheTests)

tasks.test {
    useJUnitPlatform()
    inputs.file("../realty-paper/src/main/resources/paper-plugin.yml")
    inputs.dir("../realty-paper-api/src/main/java/io/github/md5sha256/realty/api/event")
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    // Run an isolated game bus without booting a Minecraft server.
    testImplementation("net.neoforged:bus:8.0.5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // The server supplies Gson, but the standalone test runtime otherwise pulls an older copy.
    testRuntimeOnly("com.google.code.gson:gson:2.10.1")
    // The WorldEdit and WorldGuard mods use Minecraft's Guava at runtime.
    testRuntimeOnly("com.google.guava:guava:32.1.2-jre")
    implementation(project(":realty-backend"))
    implementation("org.jetbrains:annotations:26.0.2-1")

    // MiniMessage/Adventure text for messages.yml, sign lines and region profiles. Relocated in the
    // shadow jar so it cannot collide with the Adventure bundled by Treasury/Business/framework.
    implementation("net.kyori:adventure-api:4.26.1")
    implementation("net.kyori:adventure-text-minimessage:4.26.1")
    implementation("net.kyori:adventure-text-serializer-gson:4.26.1")
    implementation("net.kyori:adventure-text-serializer-plain:4.26.1")

    // Provided at runtime by the WorldGuard / WorldEdit mods (optional soft dependencies).
    for (mod in listOf("curse.maven:worldguard-neoforge-1706897:8944941", "curse.maven:worldedit-225608:5830452")) {
        compileOnly(mod)
        testImplementation(mod)
    }

    // Source substitutions in the root settings keep the mod and API revisions together.
    compileOnly("io.paradaux:hibernia-framework") { isTransitive = false }
    compileOnly("io.paradaux:treasury-api") { isTransitive = false }
    compileOnly("io.paradaux:business-api") { isTransitive = false }
    compileOnly("io.paradaux:treasury") { isTransitive = false }
    // Optional runtime soft-dependency: the LuckPerms NeoForge mod provides the API.
    compileOnly("net.luckperms:api:5.4")
}

configurations.configureEach {
    resolutionStrategy {
        force("org.slf4j:slf4j-api:2.0.9")
        force("org.apache.logging.log4j:log4j-api:2.22.1")
        force("org.apache.logging.log4j:log4j-core:2.22.1")
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(21)
}

// Bundle only the mod's third-party runtime libraries - never the NeoForge/Minecraft platform jars.
val modBundle by configurations.creating {
    extendsFrom(configurations["implementation"], configurations["runtimeOnly"])
    exclude(group = "net.neoforged", module = "neoforge")
    exclude(group = "net.neoforged", module = "neoform")
    exclude(group = "net.minecraft")
}

tasks.named<ShadowJar>("shadowJar") {
    configurations = listOf(modBundle)
    archiveClassifier.set("")
    archiveBaseName.set("realty")
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    exclude("module-info.class")

    val base = "io.github.md5sha256.realty.shaded"
    relocate("org.apache.ibatis", "$base.org.apache.ibatis")
    relocate("org.mybatis", "$base.org.mybatis")
    relocate("org.mariadb", "$base.org.mariadb")
    relocate("org.spongepowered", "$base.org.spongepowered")
    relocate("org.yaml.snakeyaml", "$base.org.yaml.snakeyaml")
    relocate("io.leangen.geantyref", "$base.io.leangen.geantyref")
    relocate("org.jetbrains.annotations", "$base.org.jetbrains.annotations")
    relocate("org.intellij.lang", "$base.org.intellij.lang")
    relocate("com.fasterxml.jackson", "$base.com.fasterxml.jackson")
    relocate("net.kyori", "$base.net.kyori")

    // Libraries already on the NeoForge server module layer; shading copies would create split
    // packages.
    exclude(
        "com/google/common/**",
        "com/google/gson/**",
        "com/google/errorprone/**",
        "com/google/j2objc/**",
        "com/google/thirdparty/**",
        "com/google/code/findbugs/**",
        "org/checkerframework/**",
        "javax/annotation/**",
        "org/slf4j/**",
        "org/apache/logging/**",
        "edu/umd/**",
    )
}

// The plain (unshaded) jar would collide with the shadow jar's file name; ship only the shadow jar.
tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named("build") {
    dependsOn(tasks.named("shadowJar"))
}
