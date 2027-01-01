plugins {
    `java-library`
}

description = "Regulus AI Persistence - Database layer for audit, kill switch, and compliance data"

dependencies {
    // Jackson 2 at the patch release in gradle.properties: this module does not use the Spring
    // dependency-management plugin, so the jackson-2-bom.version override does not reach it otherwise.
    implementation(platform("com.fasterxml.jackson:jackson-bom:${providers.gradleProperty("jackson-2-bom.version").get()}"))

    // Spring Boot Data JPA
    api("org.springframework.boot:spring-boot-starter-data-jpa")

    // PostgreSQL
    runtimeOnly("org.postgresql:postgresql:42.7.12")

    // Flyway migrations
    // Spring Boot 4 moved the Flyway auto-configuration into its own module; without it, migrations no longer run on startup.
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")

    // H2 for testing
    testRuntimeOnly("com.h2database:h2:2.2.224")

    // Observability module for audit events
    implementation(project(":platform:core:regulus-ai-observability"))

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
    testImplementation("org.testcontainers:postgresql:1.21.4")
    testImplementation("org.testcontainers:junit-jupiter:1.21.4")
}
