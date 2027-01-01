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
    testImplementation("org.springframework.boot:spring-boot-resttestclient")
    testImplementation("org.springframework.boot:spring-boot-restclient")
    api(platform(project(":platform:regulus-ai-bom")))

    // Spring Boot — only required for the optional auto-config layer
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-validation")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    // Google ADK
    api("com.google.adk:google-adk")
    // Optional dev UI bridge — surfaced when regulus.adk.dev-server.enabled=true
    compileOnly("com.google.adk:google-adk-dev")
    // Actuator is optional — secret masking activates only when it is on the classpath
    compileOnly("org.springframework.boot:spring-boot-starter-actuator")
    compileOnly("org.springframework:spring-web")
    compileOnly("jakarta.servlet:jakarta.servlet-api")

    // Regulus ADK extension surface
    api(project(":platform:core:regulus-ai-adk-plugins"))
    api(project(":platform:core:regulus-ai-adk-services"))
    api(project(":platform:core:regulus-ai-adk-a2a"))
    api(project(":platform:core:regulus-ai-compliance"))
    api(project(":platform:core:regulus-ai-governance"))
    api(project(":platform:core:regulus-ai-grc-adapters"))

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-web")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator")
}
