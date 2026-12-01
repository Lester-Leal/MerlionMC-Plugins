// MerlionMCBadges for Fabric servers: the same badge icons, links and STAFF chat pill as the Paper plugin
// (../merlionmc-badges), shown through team prefixes sent to each player instead of text display entities.
plugins {
    id("net.fabricmc.fabric-loom") version "1.19.6" // the plugins block can't read gradle.properties
}

group = "xyz.merlionmchost"
version = providers.gradleProperty("version").get()

dependencies {
    minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
    implementation("net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")
    implementation("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabric_api_version").get()}")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release = 25
    }
    processResources {
        val v = project.version
        inputs.property("version", v)
        filesMatching("fabric.mod.json") { expand("version" to v) }
    }
}
