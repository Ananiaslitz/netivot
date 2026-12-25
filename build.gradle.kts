plugins {
    kotlin("jvm") version "2.3.21" apply false
    kotlin("plugin.serialization") version "2.3.21" apply false
}

allprojects {
    group = "io.github.ananiaslitz"
    version = "1.0.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    tasks.withType<Test> {
        useJUnitPlatform()
        testLogging {
            events("passed", "skipped", "failed")
            showStandardStreams = true
        }
    }
}

tasks.register("validateWorkflows") {
    group = "verification"
    description = "Validates all bundled workflow YAML definitions"
    dependsOn(":netivot-cli:validateBundledWorkflows")
}
