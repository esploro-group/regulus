# Spring Boot 4 upgrade plan

Tracks #432. Follows #423, which moved Regulus to Spring Boot 3.5.16, the last open-source 3.5 release.

This plan is based on a trial branch (`spike/spring-boot-4`, not for merge) that moved every build file to
Spring Boot 4.2.1, compiled every module, and ran the tests of the ADK modules. Everything below marked
**verified** was observed on that branch; everything marked **to check** was not.

## Target version

Spring Boot **4.2.1**, the latest 4.x release. Google ADK 2.0.0 builds against 4.0.2, but 4.0.2 manages
httpclient5 5.5.2, which has GHSA-72q8-9rgw-5g6j (critical, fixed in 5.6.4). 4.2.1 manages 5.6.5.

Moving straight to 4.2 skips the 4.0 and 4.1 deprecation warnings: anything removed there shows up as a
compile error instead. The trial hit no such case in main code.

## What the trial changed

### Build (verified)

- `3.5.16` → `4.2.1` in the 25 build files that reference it.
- `spring-boot-starter-aop` → `spring-boot-starter-aspectj` (6 places: regulus-ai-policy, regulus-ai-kill-switch,
  regulus-ai-observability, regulus-ai-governance-starter, regulus-ai-agents-spring-boot-starter, regulus-ai-bom).
  Spring Boot 4 no longer publishes the AOP starter.
- `gradle.properties`: in Spring Boot 4, `jackson-bom.version` controls **Jackson 3** and Jackson 2 moved to
  `jackson-2-bom.version`. The 3.5 override `jackson-bom.version=2.21.7` must go. regulus-ai-persistence,
  regulus-cli and regulus-compliance-gradle-plugin read the Jackson 2 version as a Gradle property, and the
  Spring Boot BOM does not expose it as one, so `gradle.properties` must define it with a value:
  `jackson-2-bom.version=2.21.9` (the value the 4.2.1 BOM manages).
- The other overrides from #423 are no longer needed, because the 4.2.1 BOM already manages the same or a
  later version (see the table below): `netty.version`, `commons-lang3.version`, `postgresql.version`,
  `httpclient5.version`, `httpcore5.version`.
- New test dependencies, because Spring Boot 4 splits test support into one module per technology:
  - regulus-ai-persistence: `spring-boot-starter-data-jpa-test`.
  - regulus-ai-adk-spring-boot-starter: `spring-boot-resttestclient` and `spring-boot-restclient`
    (`TestRestTemplate` is built from `RestTemplateBuilder`, which now lives in `spring-boot-restclient`).

### Code (verified)

Only package moves; no logic changed.

| Class | Spring Boot 3.5 | Spring Boot 4.2.1 | Where |
|---|---|---|---|
| `EntityScan` | `boot.autoconfigure.domain` | `boot.persistence.autoconfigure` | regulus-ai-persistence (main) |
| `WebServerApplicationContext` | `boot.web.context` | `boot.web.server.context` | adk and agents starters (tests) |
| `DispatcherServletAutoConfiguration`, `WebMvcAutoConfiguration` | `boot.autoconfigure.web.servlet` | `boot.webmvc.autoconfigure` | adk starter (test) |
| `ServletWebServerFactoryAutoConfiguration` | `boot.autoconfigure.web.servlet` | removed; see below | adk starter (test) |
| `TestRestTemplate` | `boot.test.web.client` | `boot.resttestclient` | adk starter (test) |
| `DataJpaTest` | `boot.test.autoconfigure.orm.jpa` | `boot.data.jpa.test.autoconfigure` | regulus-ai-persistence (test) |
| `AutoConfigureTestDatabase` | `boot.test.autoconfigure.jdbc` | `boot.jdbc.test.autoconfigure` | regulus-ai-persistence (test) |

`ServletWebServerFactoryAutoConfiguration` no longer exists: in Spring Boot 4 each embedded server has its
own auto-configuration. `RequestCorrelationIntegrationTest` imports it to start an embedded server, so the
trial replaced it with `TomcatServletWebServerAutoConfiguration` (`boot.tomcat.autoconfigure.servlet`),
the one for Tomcat, the server the starter ships with. The test then starts Tomcat and passes.

`@SpringBootTest` no longer provides a `TestRestTemplate`: the same test needs `@AutoConfigureTestRestTemplate`.

With these changes, `compileJava compileTestJava` passes for every module (verified).

## Versions pinned directly

These declarations carry their own version, so the Spring Boot BOM does not move them. Each one has to be
raised or removed by hand (from `main` on 2027-01-01):

| Pin | Where |
|---|---|
| `junit-bom:5.10.2` (platform for every module's tests) | `build.gradle.kts` line 53 |
| `junit-jupiter:5.10.2` | regulus-cli, regulus-ai-persistence, regulus-ai-langchain4j, regulus-ai-llm, regulus-compliance-gradle-plugin |
| `junit-jupiter:5.10.0` | examples/agent-demo |
| `testcontainers:postgresql:1.21.4`, `testcontainers:junit-jupiter:1.21.4` | regulus-cli, regulus-ai-persistence |
| `flyway-core:10.10.0`, `flyway-database-postgresql:10.10.0` | regulus-ai-persistence |
| `postgresql:42.7.12` (`runtimeOnly`) | regulus-cli, regulus-ai-persistence |
| `jackson-databind:2.17.0` | regulus-ai-bom line 93 |

Spring Boot 4 manages JUnit 6 and Testcontainers 2, which renames its artefacts. Moving these is its own
step (step 2 below) rather than part of the Spring Boot switch.

## Google ADK 2.0.0 on Spring Boot 4 (verified)

- The `google-adk-parent` 2.0.0 POM sets `spring-boot.version` to 4.0.2.
- On Spring Boot 4.2.1, all tests pass in regulus-ai-adk-plugins, regulus-ai-adk-services,
  regulus-ai-adk-a2a, regulus-ai-adk-spring-boot-starter and regulus-ai-agents-spring-boot-starter.
- The nightly ADK job (`.github/workflows/nightly-adk.yml`) builds against other ADK versions with
  `-PadkVersion`. Whether those versions run on Spring Boot 4 is **to check**; older ADK releases may not.

## Resolved versions

From the runtime lockfiles of the shipped modules (`./gradlew osvLockfile`).

| Library | Spring Boot 3.5.16 (main) | Spring Boot 4.2.1 (trial) |
|---|---|---|
| Spring Framework | 6.2.19 | 7.1.1 |
| Netty | 4.1.137.Final (override; ADK asks for 4.2.7) | 4.2.22.Final |
| OpenTelemetry API | 1.49.0 (ADK asks for 1.51.0) | 1.68.0 |
| httpclient5 / httpcore5 | 5.6.4 / 5.4.3 (override) | 5.6.5 / 5.4.4 |
| Jackson 2 (`com.fasterxml`) | 2.21.7 (override) | 2.21.9 |
| Jackson 3 (`tools.jackson`) | 3.1.7 | 3.1.9 |

Both downgrades listed in #441 (Netty and OpenTelemetry) go away. regulus-ai-llm and
regulus-ai-langchain4j still resolve Jackson 2.23.0 through LangChain4j, as on main.

## Dependency scan

A scan with no ignores on the trial branch, on 2027-01-01, with the OSV-Scanner image CI pins:

- The six Spring entries in `config/osv-scanner.toml` are cleared: GHSA-qrf8-rpgm-gx6r, GHSA-96vf-qc2m-7q49,
  GHSA-9qf2-26p9-2q2q, GHSA-vw3r-pj6g-mjg8, GHSA-j9f9-w8pj-32f8, GHSA-53cv-4frm-9p27. GHSA-qrf8-rpgm-gx6r
  had no fixed release when it was added; it no longer appears against spring-boot-autoconfigure 4.2.1.
- The five Bouncy Castle entries remain (#425). They are the only high or critical findings left.

## Jackson 2 → 3

Spring Boot 4 still supports Jackson 2 through `jackson-2-bom.version`, and the trial compiled and passed
the ADK tests without touching any `ObjectMapper`. So the Jackson 3 move can come **after** the Spring Boot
move, one group of modules at a time.

### Jackson 2 next to Jackson 3 in the web starters (to check)

Compiling is not the same as serialising the same JSON. In Spring Boot 4 the web auto-configuration uses
Jackson 3. The starters declare Jackson 2 `ObjectMapper` beans (for example in `A2aAutoConfiguration` and
`McpServerAutoConfiguration`). If Spring MVC converts with Jackson 3, the configuration of those beans no
longer applies to HTTP responses, and the A2A and MCP JSON could change without a unit test failing. Step 1
adds a test that calls a real web starter endpoint and compares its JSON with what 3.5 returns.

### Code to migrate

Code that imports `com.fasterxml.jackson` (main and test, excluding annotations), counted on 2027-01-01.
Recount before each step.

| Module | Files (main / test) | References (main / test) |
|---|---|---|
| regulus-ai-grc-adapters | 11 / 4 | 30 / 10 |
| regulus-ai-observability | 4 / 2 | 19 / 7 |
| regulus-ai-agents-spring-boot-starter | 9 / 1 | 17 / 1 |
| regulus-ai-adk-plugins | 2 / 1 | 10 / 4 |
| regulus-server | 1 / 1 | 9 / 6 |
| regulus-ai-model-registry | 2 / 2 | 7 / 6 |
| regulus-ai-privacy | 1 / 0 | 6 / 0 |
| regulus-cli | 1 / 1 | 5 / 5 |
| examples/adk-quickstart | 1 / 0 | 4 / 0 |
| regulus-ai-adk-a2a | 1 / 0 | 3 / 0 |
| regulus-ai-policy | 1 / 0 | 2 / 0 |

What changes, besides the package (`com.fasterxml.jackson.databind` → `tools.jackson.databind`;
annotations stay in `com.fasterxml.jackson.annotation`):

- Mappers become immutable and are configured through builders; `JavaTimeModule` and `Jdk8Module` are built in.
- Exceptions become unchecked (`JacksonException`); `JsonProcessingException` goes.
- Tree types are renamed, for example `TextNode` → `StringNode` and `asText()` → `asString()`.
- Some defaults change (**to check** against the Jackson 3 migration guide), for example how dates are
  written and the order of properties.

The last point matters most. regulus-ai-observability (`CanonicalAuditJson`, `AuditLogger`) and
regulus-ai-grc-adapters (`ProofRecordCanonicalJson`, `AuditChainLink`) serialise JSON that feeds the audit
hash chain. A changed default would compile and still change the hash. The hash also changes if Spring
Boot 4 brings in a newer Jackson 2 that writes the same objects differently. So the vectors are pinned
first, in step 0, and hold for the whole sequence.

## Proposed order

0. **Pin the audit JSON test vectors** for regulus-ai-observability and regulus-ai-grc-adapters, on
   Spring Boot 3.5.16, before anything else moves. The canonical audit JSON feeds hashes and signatures,
   so its bytes must not change in any later step. **Any change in these vectors stops the sequence**
   until it is understood; no step updates a vector to make its tests pass.
1. **Spring Boot 4.2.1, Jackson 2 kept.** One PR, because the Spring Boot version comes from the shared BOM
   and cannot be split by module. It holds only the upgrade, with no unrelated clean-ups, so it can be
   reverted on its own:
   - the build and code changes above, and `jackson-2-bom.version=2.21.9` in `gradle.properties`;
   - drop the five version overrides (`netty.version`, `commons-lang3.version`, `postgresql.version`,
     `httpclient5.version`, `httpcore5.version`), replace `jackson-bom.version=2.21.7` with
     `jackson-2-bom.version=2.21.9`, and remove the six Spring entries from `config/osv-scanner.toml`;
   - the Flyway check (see open points);
   - a test showing that a web starter endpoint serialises a Regulus response exactly as on 3.5: record
     the response JSON on 3.5.16 first, then assert the same bytes on 4.2.1. This is where Jackson 2
     `ObjectMapper` beans next to Spring Boot 4's Jackson 3 converters would show up;
   - refresh `gradle/verification-metadata.xml` with the command in CONTRIBUTING.md section 5 (expect a
     large diff: every new Spring Boot 4 module adds entries). If the local Gradle cache already holds some
     artefacts, run it from a clean `GRADLE_USER_HOME`, or Gradle can skip entries CI then needs, as on #441;
   - a `CHANGELOG.md` bullet under `[Unreleased]` → `### Changed` that starts with `**Breaking:**`, as the
     LangChain4j upgrade (#366) does: the published BOM and starters move to Spring Boot 4 and Spring
     Framework 7, so consumers must upgrade too (see Compatibility below); and a migration note in
     `documentation/docs/`.

   Step 1 keeps the JUnit 5 pins. The trial's ADK tests passed with them in place, but if the full build
   fails at runtime on JUnit 5 against Spring Framework 7, fold step 2 into step 1.
2. **Test dependencies**: JUnit 6 (`junit-bom` in the root build and the `junit-jupiter` pins) and
   Testcontainers 2, with the pins listed above. Testcontainers 2 renames its modules (the new names, for
   example `testcontainers-postgresql` and `testcontainers-junit-jupiter`, are **to check**).
3. **Jackson 3, small modules**: regulus-ai-policy, regulus-ai-adk-a2a, regulus-ai-privacy, regulus-cli,
   regulus-server, regulus-ai-model-registry, examples/adk-quickstart.
4. **Jackson 3, larger modules**: regulus-ai-agents-spring-boot-starter, regulus-ai-adk-plugins.
5. **Jackson 3, audit JSON**: regulus-ai-observability and regulus-ai-grc-adapters, against the vectors from step 0.
6. **Clean-up**: drop `jackson-2-bom.version`, the Jackson 2 declarations and the `jackson-databind:2.17.0`
   constraint in the BOM once nothing uses them; review `jacksonAnnotationsVersion` and the `jackson3Floor`
   check from #426 (with Jackson 2.21.9, the BOM already brings `jackson-annotations` 2.21, since
   jackson-annotations is versioned by major.minor from 2.20 on); update the comments in `gradle.properties`
   and the root build that still say Regulus uses Jackson 2.

Going ahead with the upgrade itself is a maintainer decision, confirmed before step 1 is merged.

## Compatibility

Step 1 is a breaking change for anyone who imports `regulus-ai-bom` or the Regulus starters.

What changes for them:

- **Spring Boot 4.2 and Spring Framework 7 are required.** The starters are built against Spring Boot 4's
  module layout and packages, so they do not load in a Spring Boot 3.x application. Spring Boot's own
  guidance is not to support both lines from the same artefact.
- **Their build moves with ours.** Importing `regulus-ai-bom` brings the Spring Boot 4.2.1 BOM, which
  manages Spring, Jackson, Netty, JUnit and the rest at 4.x versions.
- **Starters renamed by Spring Boot 4** apply to them too, for example `spring-boot-starter-aop` →
  `spring-boot-starter-aspectj`, plus the package moves listed above if they use those classes.
- **Jakarta EE 11**: Spring Boot 4 needs a Servlet 6.1 container for war deployments.
- **Java** does not change: Regulus already targets Java 21, above Spring Boot 4's minimum.
- **Regulus's own API** does not change in step 1. Its JSON must not change either (steps 0 and 1).

Whether a Spring Boot 3.5-compatible line stays supported is a maintainer decision. The options:

- **No 3.5 line.** The last release built on Spring Boot 3.5.16 stays available but gets no more fixes.
  Simplest, and Regulus is before 1.0, where the CHANGELOG already allows breaking changes between minor
  versions.
- **A 3.5 maintenance branch** for a set time, taking security fixes only. Spring Boot 3.5.16 is the last
  open-source 3.5 release, so findings in Spring itself could not be fixed there, only ignored with a
  reason, as today.

Whichever is chosen, the release notes and the migration note in `documentation/docs/` should say it.

## Open points

- **Full build (to check).** The trial ran compilation and the ADK module tests, not `./gradlew build`.
  On main, CI runs the full `./gradlew build`, including the regulus-ai-persistence Testcontainers tests
  (green on PR #441, merged on 2026-12-31); only the nightly ADK job excludes them. Step 1 must pass the same full build.
- **Flyway (to check).** regulus-ai-persistence declares `flyway-core` 10.10.0 directly. In Spring Boot 4,
  Flyway auto-configuration moved to its own module (`spring-boot-starter-flyway`); without it, migrations
  may no longer run on startup. Compilation does not catch this. Step 1 checks it with the
  regulus-ai-persistence tests; if the migrations no longer run, it adds `spring-boot-starter-flyway`.
- **`TestRestTemplate` is deprecated in 4.2.** It still works; `RestTestClient` is its replacement.
- **Boot 3 starters (to check).** `langchain4j-spring-boot-starter` 1.25.0-beta35 and the resilience4j
  `*-spring-boot3` artefacts target Spring Boot 3.
- **Classic starters.** Spring Boot 4 offers `spring-boot-starter-classic` to keep the 3.x module layout.
  The trial did not need it.
