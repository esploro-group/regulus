plugins {
    `java-library`
    id("io.spring.dependency-management") version "1.1.7"
    id("com.gradleup.shadow") version "8.3.5"
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:3.5.16")
    }
}

dependencies {
    implementation(platform(project(":platform:regulus-ai-bom")))

    // The controls themselves: the same plugin instances the Java ADK Runner uses.
    implementation(project(":platform:core:regulus-ai-adk-plugins"))
    implementation(project(":platform:core:regulus-ai-compliance"))
    implementation(project(":platform:core:regulus-ai-model-registry"))
    implementation(project(":platform:core:regulus-ai-observability"))

    implementation("info.picocli:picocli:4.7.6")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jdk8")
    implementation("org.slf4j:slf4j-api")
    runtimeOnly("ch.qos.logback:logback-classic")

    testImplementation("org.yaml:snakeyaml")

    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core:3.25.3")
}

tasks.test {
    testLogging {
        events("passed", "skipped", "failed")
    }
}

tasks.shadowJar {
    archiveBaseName.set("regulus-server")
    archiveClassifier.set("")
    archiveVersion.set(project.version.toString())
    isZip64 = true // the ADK and its Google Cloud dependencies are over 65535 entries
    mergeServiceFiles()
    manifest {
        attributes(mapOf(
            "Main-Class" to "group.esploro.regulus.server.RegulusServer",
            "Implementation-Version" to project.version
        ))
    }
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named("build") {
    dependsOn(tasks.shadowJar)
}
