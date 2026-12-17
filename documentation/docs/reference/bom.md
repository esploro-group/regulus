# BOM coordinates

!!! warning "Not published yet"
    Regulus is not on Maven Central or the Gradle Plugin Portal yet. Build from
    source and run `./gradlew publishToMavenLocal`, add `mavenLocal()` to your
    repositories, and use version `0.2.0-SNAPSHOT` instead of the version shown
    below. See [Install the CLI](../getting-started/install-cli.md) and [#6](https://github.com/esploro-group/regulus/issues/6).

The Regulus BOM pins versions for every Regulus module plus the ADK
versions Regulus is tested against.

## Use the BOM

```kotlin
dependencies {
    implementation(platform("group.esploro:regulus-ai-bom:0.1.0"))

    // ADK
    implementation("com.google.adk:google-adk")
    implementation("com.google.adk:google-adk-dev")  // optional dev UI

    // Regulus ADK extension surface
    implementation("group.esploro:regulus-ai-adk-plugins")
    implementation("group.esploro:regulus-ai-adk-services")
    implementation("group.esploro:regulus-ai-adk-a2a")
    implementation("group.esploro:regulus-ai-compliance")

    // Spring Boot starter — optional
    implementation("group.esploro:regulus-ai-adk-spring-boot-starter")
}
```

## What's pinned

- `com.google.adk:google-adk:2.0.0`
- `com.google.adk:google-adk-dev:2.0.0`

The ADK version is set once, as `adkVersion` in the root `gradle.properties`. Build against
another release with `-PadkVersion=1.16.0`; the nightly job tests the newest 1.x and the newest
release overall.
- All `group.esploro:*` modules at the current Regulus version
- Spring Boot 3.3
- Resilience4j 2.2
- Spring Kafka 3.2
- OpenTelemetry 1.38
- Jackson 2.17

## Versioning policy

- `0.x` — public preview. Breaking changes allowed at minor bumps.
- `1.x` — stable. SemVer.
- ADK pin: tested compatibility, but Regulus runs nightly CI against
  `1.+` to surface drift early.

## Snapshots

`-SNAPSHOT` versions are published to Sonatype OSSRH snapshots:

```kotlin
repositories {
    mavenCentral()
    maven("https://s01.oss.sonatype.org/content/repositories/snapshots/")
}
```
