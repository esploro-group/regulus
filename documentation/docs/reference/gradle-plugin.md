# Gradle plugin (`group.esploro.compliance`)

!!! warning "Not published yet"
    The `group.esploro.compliance` plugin is not on the Gradle Plugin Portal yet,
    so the `plugins {}` block below will not resolve. See [#6](https://github.com/esploro-group/regulus/issues/6) and
    [Project status](../status.md).

Apply:

```kotlin
plugins {
    id("group.esploro.compliance") version "0.1.0"
}

regulusCompliance {
    profiles = listOf("eu-ai-act", "uk-gdpr", "fca-sysc")
    policySources = listOf("src/main/resources/policies")
    matrixOutput = "build/regulus/coverage-matrix.md"
    adkVersion = "2.0.0" // defaults to the ADK version the plugin was built against
}
```

## Tasks

### `regulusComplianceScan`

Fails the build if `regulusCompliance.profiles` is empty. Wire into your
verification phase:

```kotlin
tasks.named("check") { dependsOn("regulusComplianceScan") }
```

### `regulusPolicyCompile`

Validates every path in `regulusCompliance.policySources` against the
Regulus [policy language](../advanced/policy-language.md). Each entry is one
policy file or a directory of `*.yaml` / `*.yml` files (recursive). A missing
path, a directory with no policy files, or any document that fails parsing or
validation fails the build with the file name and the problem. With no
`policySources` declared the task does nothing.

```kotlin
tasks.named("check") { dependsOn("regulusPolicyCompile") }
```

### `regulusComplianceMatrix`

Renders the regulation × control matrix as Markdown. Useful for
checking in alongside docs:

```bash
./gradlew regulusComplianceMatrix
# writes build/regulus/coverage-matrix.md
```

### `regulusAdkDoctor`

Sanity-checks the project's ADK + Regulus wiring. Warns on:

- `com.google.adk:google-adk` missing from the classpath.
- `regulusCompliance.profiles` empty.

Run before `adk deploy`:

```bash
./gradlew regulusAdkDoctor
```

## Why this mirrors ADK's own `maven_plugin/`

ADK ships an official Maven plugin in `google/adk-java/maven_plugin/` with
similar UX. Regulus' Gradle plugin matches the shape so the cross-
toolchain story is symmetric for any developer moving between ADK's own
tooling and the Regulus extensions.
