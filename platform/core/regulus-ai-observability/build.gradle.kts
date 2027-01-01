plugins {
    `java-library`
    id("org.springframework.boot") version "4.2.1" apply false
    id("io.spring.dependency-management") version "1.1.7"
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:4.2.1")
    }
}

dependencies {
    api(platform(project(":platform:regulus-ai-bom")))

    // KeyProvider SPI shared with A2A signing
    api(project(":platform:core:regulus-ai-identity"))

    // Spring Boot (optional — auto-configuration activates only when Spring is on the classpath)
    compileOnly("org.springframework.boot:spring-boot-starter")
    compileOnly("org.springframework.boot:spring-boot-starter-actuator")
    compileOnly("org.springframework.boot:spring-boot-starter-aspectj")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    // Micrometer for metrics
    api("io.micrometer:micrometer-core")
    implementation("io.micrometer:micrometer-registry-prometheus")

    // OpenTelemetry for distributed tracing
    implementation("io.opentelemetry:opentelemetry-api")

    // Kafka for audit events (optional)
    compileOnly("org.springframework.kafka:spring-kafka")
    compileOnly("org.apache.kafka:kafka-clients:3.7.0")

    // JSON for audit event serialization
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jdk8")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.apache.kafka:kafka-clients:3.7.0")
}

val verifyNoSpringRuntimeDependencies by tasks.registering {
    group = "verification"
    description = "Fails if any org.springframework artifact is present on runtimeClasspath."
    doLast {
        val springArtifacts = configurations.runtimeClasspath.get()
            .resolvedConfiguration
            .resolvedArtifacts
            .filter {
                val g = it.moduleVersion.id.group
                g == "org.springframework" || g.startsWith("org.springframework.")
            }
            .map { "${it.moduleVersion.id.group}:${it.moduleVersion.id.name}:${it.moduleVersion.id.version}" }
            .sorted()
        check(springArtifacts.isEmpty()) {
            "Unexpected org.springframework artifacts on ${project.path} runtimeClasspath: $springArtifacts"
        }
    }
}

tasks.named("check") {
    dependsOn(verifyNoSpringRuntimeDependencies)
}
