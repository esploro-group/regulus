plugins {
    `java-library`
    id("com.gradleup.shadow") version "8.3.5"
}

dependencies {
    // Jackson 2 at the patch release in gradle.properties: this module does not use the Spring
    // dependency-management plugin, so the jackson-2-bom.version override does not reach it otherwise.
    implementation(platform("com.fasterxml.jackson:jackson-bom:${providers.gradleProperty("jackson-2-bom.version").get()}"))

    implementation("info.picocli:picocli:4.7.6")
    annotationProcessor("info.picocli:picocli-codegen:4.7.6")

    // No Spring, no ADK runtime dependency — the CLI is a thin scaffolding tool.
    // Keeping the fat jar small.
    implementation("com.fasterxml.jackson.core:jackson-databind:2.17.0")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.0")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jdk8:2.17.0")

    // Audit-chain verification: depend on the leaf identity module + the
    // chain SPI from observability. Spring transitives are excluded so the
    // shadow jar stays small.
    implementation(project(":platform:core:regulus-ai-compliance"))
    implementation(project(":platform:core:regulus-ai-governance"))
    implementation(project(":platform:core:regulus-ai-identity"))
    implementation(project(":platform:core:regulus-ai-policy-language"))
    implementation("org.yaml:snakeyaml:2.2")
    implementation(project(":platform:core:regulus-ai-observability")) {
        exclude(group = "org.springframework")
        exclude(group = "org.springframework.boot")
        exclude(group = "io.micrometer")
        exclude(group = "io.opentelemetry")
    }

    // `regulus audit verify --jdbc-url` reads sealed chains from Postgres.
    runtimeOnly("org.postgresql:postgresql:42.7.12")

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
    testImplementation("org.testcontainers:postgresql:1.21.4")
    testImplementation("org.testcontainers:junit-jupiter:1.21.4")
}

// The ADK version the scaffold pins comes from adkVersion in the root gradle.properties
// (overridable with -PadkVersion). It is written into a generated constant so the CLI,
// its tests and the Gradle plugin all see the same value.
val adkVersion: String = providers.gradleProperty("adkVersion").get()
val generateBuildInfo by tasks.registering {
    val outDir = layout.buildDirectory.dir("generated/sources/buildinfo/java/main")
    inputs.property("adkVersion", adkVersion)
    outputs.dir(outDir)
    doLast {
        val file = outDir.get().file("group/esploro/regulus/cli/BuildInfo.java").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package group.esploro.regulus.cli;
            |
            |/** Generated from gradle.properties at build time. Do not edit. */
            |public final class BuildInfo {
            |    private BuildInfo() {}
            |
            |    /** Google ADK (Java) version that Regulus is built and tested against. */
            |    public static final String ADK_VERSION = "$adkVersion";
            |}
            |""".trimMargin()
        )
    }
}
sourceSets.main {
    java.srcDir(generateBuildInfo)
}

// Bundle the Gradle wrapper (scripts + jar + properties) so `regulus init` can
// materialise a runnable project on a machine with only JDK 21 installed.
tasks.processResources {
    from(rootProject.file("gradle/wrapper")) {
        into("wrapper")
        // ShadowJar expands nested .jar files; keep the wrapper jar as an opaque resource.
        exclude("gradle-wrapper.jar")
    }
    from(rootProject.file("gradle/wrapper/gradle-wrapper.jar")) {
        into("wrapper")
        rename { "gradle-wrapper.jar.bin" }
    }
    from(rootProject.file("gradlew")) { into("wrapper") }
    from(rootProject.file("gradlew.bat")) { into("wrapper") }
}

tasks.withType<JavaCompile> {
    options.compilerArgs.add("-Aproject=${project.group}/${project.name}")
}

tasks.withType<Test> {
    useJUnitPlatform()
}

tasks.shadowJar {
    archiveBaseName.set("regulus-cli")
    archiveClassifier.set("")          // Replace the plain jar — see jar disable below.
    archiveVersion.set(project.version.toString())
    mergeServiceFiles()
    manifest {
        attributes(mapOf(
            "Main-Class" to "group.esploro.regulus.cli.RegulusCli",
            "Implementation-Version" to project.version
        ))
    }
}

// Disable the plain jar so its output doesn't collide with shadowJar's
// (which uses the empty classifier). The fat jar is the canonical
// CLI distribution artefact.
tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named("build") {
    dependsOn(tasks.shadowJar)
}
