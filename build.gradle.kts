plugins {
    java
    id("xyz.jpenilla.run-paper") version "2.3.1"
}

group = "net.ucucraft"
version = "0.9.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.4.build.61-alpha")
    // Both ship with Paper: Gson for the account file and Telegram JSON, log4j to keep passwords out of the console log.
    compileOnly("com.google.code.gson:gson:2.11.0")
    compileOnly("org.apache.logging.log4j:log4j-core:2.26.1")
    testImplementation("io.papermc.paper:paper-api:26.4.build.61-alpha")
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation("org.apache.logging.log4j:log4j-core:2.26.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release.set(25)
    }
    processResources {
        filteringCharset = "UTF-8"
        val props = mapOf("version" to project.version)
        inputs.properties(props)
        filesMatching("plugin.yml") {
            expand(props)
        }
    }
    test {
        useJUnitPlatform()
    }
    runServer {
        minecraftVersion("26.4")
    }
}
