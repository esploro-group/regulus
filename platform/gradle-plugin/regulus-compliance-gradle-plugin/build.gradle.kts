plugins {
    `java-gradle-plugin`
    `maven-publish`
    id("com.gradle.plugin-publish") version "1.2.1"
}

dependencies {
    implementation(gradleApi())
    // Same Jackson 2 release as the rest of Regulus; no BOM here, because a platform in a Gradle
    // plugin becomes a constraint on users' buildscript classpath.
    implementation("com.fasterxml.jackson.core:jackson-databind:${providers.gradleProperty("jackson-2-bom.version").get()}")
    implementation("org.yaml:snakeyaml:2.2")

    // Re-use the CLI's Scaffold logic so `gradle initRegulusAgent` produces
    // identical output to `regulus init`.
    implementation(project(":platform:cli:regulus-cli"))
    // Policy sources are validated with the same parser the runtime and CLI use.
    implementation(project(":platform:core:regulus-ai-policy-language"))

    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testImplementation("org.assertj:assertj-core:3.25.3")
    testImplementation(gradleTestKit())
}

gradlePlugin {
    website = "https://github.com/esploro-group/regulus"
    vcsUrl = "https://github.com/esploro-group/regulus.git"

    plugins {
        create("regulusCompliance") {
            id = "group.esploro.compliance"
            implementationClass = "group.esploro.regulus.gradle.RegulusCompliancePlugin"
            displayName = "Regulus Compliance Gradle Plugin"
            description = "Build-time checks and codegen for ADK agents using the Regulus EU+UK compliance plane."
            tags = listOf("adk", "ai", "compliance", "gdpr", "eu-ai-act", "fca", "regtech")
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// The plugin's runtime classpath transitively includes the CLI fat jar
// (we depend on :platform:cli:regulus-cli). Gradle's pluginUnderTestMetadata
// task consumes that classpath but doesn't infer the shadowJar producer;
// declare it explicitly so the validation gate is satisfied.
tasks.named("pluginUnderTestMetadata") {
    dependsOn(":platform:cli:regulus-cli:shadowJar")
}
