// MerlionMCAuth for Fabric servers: the same login rules, account database and dashboard commands as the Paper
// plugin (../merlionmc-auth). The platform-independent classes are taken from that project's sources at build time,
// not copied, so a fix there is a fix here.
plugins {
    id("net.fabricmc.fabric-loom") version "1.19.6" // the plugins block can't read gradle.properties
}

group = "xyz.merlionmchost"
version = providers.gradleProperty("version").get()

repositories {
    maven("https://repo.opencollab.dev/main/") // GeyserMC (Floodgate API)
}

val bouncycastle = "1.87"
val sqliteJdbc = "3.49.1.0"

dependencies {
    minecraft("com.mojang:minecraft:${providers.gradleProperty("minecraft_version").get()}")
    implementation("net.fabricmc:fabric-loader:${providers.gradleProperty("loader_version").get()}")
    implementation("net.fabricmc.fabric-api:fabric-api:${providers.gradleProperty("fabric_api_version").get()}")
    // Paper hands plugins these; Fabric doesn't, so they ship inside the mod (jar-in-jar).
    implementation("org.bouncycastle:bcprov-jdk18on:$bouncycastle")
    include("org.bouncycastle:bcprov-jdk18on:$bouncycastle")
    implementation("org.xerial:sqlite-jdbc:$sqliteJdbc")
    include("org.xerial:sqlite-jdbc:$sqliteJdbc")
    // Floodgate for Fabric has the same API: optional at runtime (Bedrock players skip login when it's there).
    compileOnly("org.geysermc.floodgate:api:2.2.5-SNAPSHOT")
}

// The classes shared with the Paper plugin: no Bukkit or Paper in them.
val shared = listOf("AccountStore", "AdminJson", "FloodgateBedrock", "LoginGuard", "OwnerCodes", "PasswordHasher", "PasswordRules", "SensitiveLogFilter")
val syncShared by tasks.registering(Sync::class) {
    from("../merlionmc-auth/src/main/java/xyz/merlionmchost/auth") { include(shared.map { "$it.java" }) }
    into(layout.buildDirectory.dir("shared/xyz/merlionmchost/auth"))
}
sourceSets.main { java.srcDir(layout.buildDirectory.dir("shared")) }

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    compileJava {
        dependsOn(syncShared)
        options.encoding = "UTF-8"
        options.release = 25
    }
    processResources {
        val v = project.version
        inputs.property("version", v)
        filesMatching("fabric.mod.json") { expand("version" to v) }
    }
}
