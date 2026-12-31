plugins {
    `java-library`
}

description = "Regulus AI Persistence - Database layer for audit, kill switch, and compliance data"

dependencies {
    // Jackson 2 at the patch release in gradle.properties: this module does not use the Spring
    // dependency-management plugin, so the jackson-bom.version override does not reach it otherwise.
    implementation(platform("com.fasterxml.jackson:jackson-bom:${providers.gradleProperty("jackson-bom.version").get()}"))

    // Spring Boot Data JPA
    api("org.springframework.boot:spring-boot-starter-data-jpa")

    // PostgreSQL
    runtimeOnly("org.postgresql:postgresql:42.7.12")

    // Flyway migrations
    implementation("org.flywaydb:flyway-core:10.10.0")
    implementation("org.flywaydb:flyway-database-postgresql:10.10.0")

    // H2 for testing
    testRuntimeOnly("com.h2database:h2:2.2.224")

    // Observability module for audit events
    implementation(project(":platform:core:regulus-ai-observability"))

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
    testImplementation("org.testcontainers:postgresql:1.21.4")
    testImplementation("org.testcontainers:junit-jupiter:1.21.4")
}
