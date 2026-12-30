plugins {
    `java-library`
    id("io.spring.dependency-management") version "1.1.7"
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:3.5.16")
    }
}

dependencies {
    api(platform(project(":platform:regulus-ai-bom")))

    // Maps Identity onto the policy-model PolicyContext. Kept in its own module so
    // regulus-ai-identity stays a true leaf.
    api(project(":platform:core:regulus-ai-identity"))
    api(project(":platform:core:regulus-ai-policy"))

    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core:3.25.3")
}

tasks.test {
    useJUnitPlatform()
}
