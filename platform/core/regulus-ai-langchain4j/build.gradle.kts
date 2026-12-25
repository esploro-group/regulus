plugins {
    id("io.spring.dependency-management") version "1.1.5"
}

dependencies {
    api(platform(project(":platform:regulus-ai-bom")))
    api(project(":platform:core:regulus-ai-privacy"))
    // Version comes from the Regulus BOM (LangChain4j 1.25.x, shared with regulus-ai-llm).
    api("dev.langchain4j:langchain4j")
    api("dev.langchain4j:langchain4j-core")

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
}
