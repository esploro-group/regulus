plugins {
    `java-library`
    id("org.springframework.boot") version "3.5.16" apply false
    id("io.spring.dependency-management") version "1.1.7"
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:3.5.16")
    }
}

dependencies {
    api(platform(project(":platform:regulus-ai-bom")))

    // Core safety modules
    api(project(":platform:core:regulus-ai-privacy"))
    api(project(":platform:core:regulus-ai-kill-switch"))
    api(project(":platform:core:regulus-ai-policy"))
    // Audit events for gateway residency decisions
    api(project(":platform:core:regulus-ai-observability"))

    // Spring Boot
    api("org.springframework.boot:spring-boot-starter")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

tasks.processTestResources {
    // The /model/info response recorded from a real gateway, shared with the resolver's tests.
    from(rootProject.file("platform/core/regulus-ai-policy/src/test/resources/gateway/litellm-model-info.json"))
}
