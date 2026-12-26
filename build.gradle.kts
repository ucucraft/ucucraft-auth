plugins {
    java
    id("xyz.jpenilla.run-paper") version "2.3.1"
}

group = "net.ucucraft"
version = "0.9.0"

sourceSets {
    // The lobby world, a Minestom server the proxy runs in its own class loader (see LobbyHost).
    create("lobby")
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.4.1.build.90-beta")
    // Both ship with Paper: Gson for the account file and Telegram JSON, log4j to keep passwords out of the console log.
    compileOnly("com.google.code.gson:gson:2.11.0")
    compileOnly("org.apache.logging.log4j:log4j-core:2.26.1")
    // The same jar runs on Velocity as the proxy's login, resource pack and restart gate.
    compileOnly("com.velocitypowered:velocity-api:4.4.1")
    // Ships with Paper and Velocity: the config and language files on both.
    compileOnly("org.yaml:snakeyaml:2.4")
    // Ships with Velocity (4.2.22 in Velocity 4.4.1): the packs are served from the proxy's own port.
    compileOnly("io.netty:netty-transport:4.2.22.Final")
    compileOnly("io.netty:netty-buffer:4.2.22.Final")
    testImplementation("io.papermc.paper:paper-api:26.4.1.build.90-beta")
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation("org.apache.logging.log4j:log4j-core:2.26.1")
    testImplementation("com.velocitypowered:velocity-api:4.4.1")
    testImplementation("org.yaml:snakeyaml:2.4")
    testImplementation("io.netty:netty-transport:4.2.22.Final")
    testImplementation("io.netty:netty-buffer:4.2.22.Final")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Only for HubPlan, which has no Minestom types.
    testImplementation(sourceSets["lobby"].output)
    // The lobby speaks exactly one Minecraft version, which must be the game server's.
    // Build for another with -PminestomVersion=2026.12.14a-26.4 (versions: net.minestom:minestom on Maven Central).
    "lobbyImplementation"("net.minestom:minestom:" + (findProperty("minestomVersion") ?: "2026.12.17a-26.4.1"))
    // The hub's messages come from the language files as MiniMessage; the version is Minestom's Adventure.
    "lobbyImplementation"("net.kyori:adventure-text-minimessage:5.2.0")
    // Minestom logs through SLF4J; this sends it to java.util.logging, which ends in Velocity's log.
    "lobbyRuntimeOnly"("org.slf4j:slf4j-jdk14:2.0.20")
}

// The lobby's classes and every jar it needs, packed into the plugin jar under lobby/ with an index.
val lobbyJar = tasks.register<Jar>("lobbyJar") {
    archiveFileName.set("lobby-server.jar")
    destinationDirectory.set(layout.buildDirectory.dir("lobby-jar"))
    from(sourceSets["lobby"].output)
}
val lobbyBundle = tasks.register<Sync>("lobbyBundle") {
    val runtime = configurations["lobbyRuntimeClasspath"]
    from(lobbyJar)
    from(runtime)
    into(layout.buildDirectory.dir("lobby-bundle/lobby"))
    doLast {
        val names = destinationDir.listFiles()!!.filter { it.name.endsWith(".jar") }.map { it.name }.sorted()
        destinationDir.resolve("index.txt").writeText(names.joinToString("\n") + "\n")
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release.set(25)
    }
    named<JavaCompile>("compileLobbyJava") {
        options.encoding = "UTF-8"
        options.release.set(25)
    }
    processResources {
        from(lobbyBundle.map { it.destinationDir.parentFile })
        filteringCharset = "UTF-8"
        val props = mapOf("version" to project.version)
        inputs.properties(props)
        filesMatching(listOf("plugin.yml", "velocity-plugin.json")) {
            expand(props)
        }
    }
    test {
        useJUnitPlatform()
    }
    runServer {
        minecraftVersion("26.4.1")
    }
}
