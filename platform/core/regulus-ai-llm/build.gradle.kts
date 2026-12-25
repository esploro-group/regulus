plugins {
    `java-library`
}

description = "Regulus AI LLM - Multi-provider LLM abstraction layer"

dependencies {
    api(platform(project(":platform:regulus-ai-bom")))

    // Spring Boot
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-webflux")

    // LangChain4j Core and providers — versions come from the Regulus BOM
    api("dev.langchain4j:langchain4j")
    api("dev.langchain4j:langchain4j-core")
    implementation("dev.langchain4j:langchain4j-open-ai")
    implementation("dev.langchain4j:langchain4j-anthropic")
    implementation("dev.langchain4j:langchain4j-vertex-ai-gemini")
    implementation("dev.langchain4j:langchain4j-azure-open-ai")

    // Token counting
    implementation("com.knuddels:jtokkit:1.0.0")

    // Resilience4j for circuit breakers
    api("io.github.resilience4j:resilience4j-circuitbreaker:2.2.0")
    api("io.github.resilience4j:resilience4j-retry:2.2.0")
    api("io.github.resilience4j:resilience4j-ratelimiter:2.2.0")
    api("io.github.resilience4j:resilience4j-timelimiter:2.2.0")

    // Observability
    implementation(project(":platform:core:regulus-ai-observability"))

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
    testImplementation("org.mockito:mockito-core:5.11.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
