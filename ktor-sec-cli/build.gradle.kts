plugins {
    kotlin("jvm")
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.sec.cli.WorkflowCliKt")
}

dependencies {
    implementation(project(":ktor-sec-core"))

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
}

tasks.register<JavaExec>("validateBundledWorkflows") {
    group = "verification"
    description = "Validates all bundled workflow YAML definitions offline"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.sec.cli.WorkflowCliKt")
    args("validate", "${rootProject.projectDir}/ktor-sec-server/src/main/resources/workflows")
}
