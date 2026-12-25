plugins {
    id("io.spring.dependency-management") version "1.1.5"
}

dependencies {
    api(platform(project(":platform:regulus-ai-bom")))
    api(project(":platform:core:regulus-ai-privacy"))
    // dev.langchain4j.guardrail was introduced in 1.1.0; the BOM's 0.35.0 predates it.
    // Pinned here only so existing LangChain4j 0.35.0 modules remain untouched.
    api("dev.langchain4j:langchain4j:1.25.0")
    api("dev.langchain4j:langchain4j-core:1.25.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
}
