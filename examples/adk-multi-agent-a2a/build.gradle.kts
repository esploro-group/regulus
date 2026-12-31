plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    val adkVersion: String = providers.gradleProperty("adkVersion").get() // root gradle.properties
    implementation("com.google.adk:google-adk:$adkVersion")

    implementation(project(":platform:starters:regulus-ai-adk-spring-boot-starter"))
    implementation(project(":platform:core:regulus-ai-adk-a2a"))
    implementation(project(":platform:core:regulus-ai-adk-plugins"))
    implementation(project(":platform:core:regulus-ai-compliance"))

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
