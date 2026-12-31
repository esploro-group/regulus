# ADK quickstart

!!! warning "Status"
    Regulus is not on Maven Central or the Gradle Plugin Portal yet. Build from
    source and run `./gradlew publishToMavenLocal`; the build file below then
    resolves `0.2.0-SNAPSHOT` from `mavenLocal()`. See [Install the CLI](install-cli.md) and [#6](https://github.com/esploro-group/regulus/issues/6).

An ADK agent with the Regulus controls running in its `Runner`, first as a ready-made example
that runs offline, then as a project of your own. For Python agents, see
[Other ADK languages](other-languages.md).

## 1. Run the example (offline, no API keys)

From a clone of the repository:

```bash
./gradlew :examples:adk-quickstart:bootRun
```

The example is a Spring Boot console app with one `LlmAgent` and a scripted stand-in for Gemini.
It runs five turns, each showing a control at work, then checks the audit chain:

```text
Regulus plugins on the ADK Runner, in order: regulus-audit -> regulus-kill-switch -> regulus-identity-expiry -> regulus-data-residency -> regulus-policy -> regulus-model-risk -> regulus-privacy

1. PII is redacted before the model sees it
   model saw: My NINO is <NINO_1> and my email is <EMAIL_1>. What is my balance?
   agent: Your balance is 1200 GBP.
2. A call with no purpose code is blocked (UK GDPR Art. 5(1)(b))
   agent: Regulus blocked this call (regulus-policy: missing_purpose). ... [UK GDPR Art. 5(1)(b)]
3. A call routed outside europe-west2 is refused
   agent: Regulus blocked this call (regulus-data-residency: residency_violation). ... [GDPR Arts. 44-49]
4. The kill switch stops the agent
   agent: Regulus stopped this run (regulus-kill-switch: kill_switch_active). ... [EU AI Act Art. 14(4)(e)]
5. Two operators switch it back off, and the agent runs again
   agent: You said: Hello

Audit chain: 13 events in build/regulus-audit.jsonl, hash chain verified
```

Check the same file with the CLI:

```bash
./gradlew :platform:cli:regulus-cli:shadowJar
java -jar platform/cli/regulus-cli/build/libs/regulus-cli-0.2.0-SNAPSHOT.jar \
    audit verify examples/adk-quickstart/build/regulus-audit.jsonl
```

## 2. Your own project

`build.gradle.kts`:

```kotlin
plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories {
    mavenCentral()
    mavenLocal() // until Regulus is on Maven Central; run ./gradlew publishToMavenLocal in a Regulus clone
}

dependencies {
    implementation("com.google.adk:google-adk:2.0.0")
    implementation(platform("group.esploro:regulus-ai-bom:0.2.0-SNAPSHOT")) // from mavenLocal() until released
    implementation("group.esploro:regulus-ai-adk-spring-boot-starter")
    implementation("org.springframework.boot:spring-boot-starter")
}
```

`src/main/resources/application.yaml`:

```yaml
regulus:
  compliance:
    profiles: [uk-gdpr]               # one profile is enough to start
  adk:
    name: my-first-agent              # the ADK app name
    session-service:
      kind: in-memory                 # vertex-ai or firestore for production
      location: europe-west2          # must be inside residency.allowed-regions
    audit:
      sink: jsonl                     # stdout, jsonl or kafka
      file: regulus-audit.jsonl
    residency:
      allowed-regions: [europe-west2]
    model-risk:
      tenant-tier: STANDARD
```

The agent: define it as a bean. The starter builds the Regulus plugins from the YAML and creates
an ADK `Runner` for the agent with them registered, in the
[documented order](../plugins/index.md#order-and-how-a-block-is-reported).

```java
@SpringBootApplication
public class App {
    public static void main(String[] args) { SpringApplication.run(App.class, args); }

    @Bean
    BaseAgent rootAgent() {
        return LlmAgent.builder()
            .name("greeter")
            .model("gemini-2.5-flash")        // needs GOOGLE_API_KEY or Vertex AI credentials
            .instruction("Greet the user, then ask how you can help.")
            .build();
    }
}
```

Use the `Runner` bean, and pass the caller's details in session state (constants in
`RegulusState`):

```java
@Component
class Chat {
    private final Runner runner;
    Chat(Runner runner) { this.runner = runner; }

    String ask(String userId, String text) {
        Session session = runner.sessionService().createSession(runner.appName(), userId,
            Map.<String, Object>of(RegulusState.PURPOSE_CODE, "customer-support",
                   RegulusState.REGION, "europe-west2",
                   RegulusState.TENANT_ID, "acme"), null).blockingGet();
        Content message = Content.builder().role("user").parts(Part.fromText(text)).build();
        return runner.runAsync(userId, session.id(), message)
            .filter(e -> e.finalResponse())
            .map(Event::stringifyContent)
            .blockingLast("");
    }
}
```

If you build your own `Runner`, the starter leaves it alone; inject the `RegulusPlugins` bean and
pass `regulusPlugins.asList()` to `Runner.builder().plugins(...)`. Without Spring, build them
with `RegulusPlugins.builder(profile)`; see [Plugins](../plugins/index.md#composing-them).

## Next

- [Your first compliant agent](first-compliant-agent.md): more profiles, and the failure modes
  to try.
- [Plugins](../plugins/index.md): what each control does and how a block is reported.
- [Multi-agent with A2A](multi-agent-a2a.md) and
  [Deploy to Vertex AI Agent Engine](vertex-deploy.md).
