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

    // Core governance modules
    api(project(":platform:core:regulus-ai-policy"))
    api(project(":platform:core:regulus-ai-kill-switch"))
    api(project(":platform:core:regulus-ai-observability"))

    // Spring Boot
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-aspectj")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
