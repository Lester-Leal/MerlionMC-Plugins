plugins {
    java
    // ./gradlew runServer: a real Paper test server in ./run with this plugin loaded.
    id("xyz.jpenilla.run-paper") version "3.1.0"
}

group = "xyz.merlionmchost"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

// Built against Paper 1.19.4, the first version with text displays, and for Java 17, so one jar runs on every Paper
// and Purpur from 1.19.4 to 26.3. Newer APIs (several resource packs at once, 1.20.3+) are looked up at runtime.
val paperApiMin = "1.19.4-R0.1-SNAPSHOT"
val apiVersion = "1.19" // plugin.yml api-version: Paper refuses plugins that declare a newer one than the server
val minecraft = providers.gradleProperty("mc").getOrElse("26.3") // ./gradlew runServer -Pmc=1.20.4

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiMin")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release = 17 // Paper 1.19.4 and 1.20.4 servers run Java 17
    }
    processResources {
        val props = mapOf("version" to project.version, "minecraft" to apiVersion)
        inputs.properties(props)
        filesMatching("plugin.yml") { expand(props) }
    }
    runServer {
        minecraftVersion(minecraft)
        // 25565 is the local MerlionMC gateway and 25590 the MerlionMCAuth test server: join this one at localhost:25591.
        args("--port", "25591", "--nogui")
        jvmArgs("-Dcom.mojang.eula.agree=true")
        // MerlionMCAuth (offline mode: badges show once a player logs in) comes from the sibling project's build.
        pluginJars(files("../merlionmc-auth/build/libs/MerlionMCAuth-0.2.0.jar"))
    }
}
