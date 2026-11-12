plugins {
    kotlin("jvm") version "2.1.10" apply false
    kotlin("plugin.serialization") version "2.1.10" apply false
}

allprojects {
    group = "com.sec"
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
    dependsOn(":ktor-sec-cli:validateBundledWorkflows")
}
