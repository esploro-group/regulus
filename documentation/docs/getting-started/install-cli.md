# Install the CLI

The `regulus` CLI is a single fat jar plus a tiny shell shim.

!!! warning "Until the first Maven Central release, build from source"
    Regulus is not on Maven Central yet, and the released CLI jar (v0.2.1)
    predates the move to `group.esploro`: projects it scaffolds depend on
    `com.neullabs` coordinates that were never published, so they do not
    build. Use the build-from-source route below. See
    [Project status](../status.md) and
    [#6](https://github.com/esploro-group/regulus/issues/6).

## Build from source (works today)

You need JDK 21 and git.

```bash
git clone https://github.com/esploro-group/regulus.git
cd regulus
./gradlew --no-daemon build -x :platform:core:regulus-ai-persistence:test
./gradlew publishToMavenLocal          # installs group.esploro:*:0.2.0-SNAPSHOT into ~/.m2
./gradlew :platform:cli:regulus-cli:shadowJar

java -jar platform/cli/regulus-cli/build/libs/regulus-cli-0.2.0-SNAPSHOT.jar --help
```

Then scaffold a project against the modules you just published. Pass
`--regulus-version`, because the CLI still defaults to `0.1.0`
([#7](https://github.com/esploro-group/regulus/issues/7)):

```bash
java -jar platform/cli/regulus-cli/build/libs/regulus-cli-0.2.0-SNAPSHOT.jar init my-agent \
    --dir .. \
    --profiles=uk-gdpr --frameworks=iso-42001 \
    --regulus-version=0.2.0-SNAPSHOT

# The scaffold ships a gradlew shim that needs a system Gradle (8.5+) once:
#   (cd ../my-agent && gradle wrapper)
# Without a system Gradle, copy the wrapper from the Regulus clone:
cp gradlew ../my-agent/ && cp -r gradle ../my-agent/
cd ../my-agent && ./gradlew bootRun
```

The scaffolded build resolves Regulus from `mavenLocal()`. The app starts on
port 8080; its `POST /chat` endpoint is a stub that echoes the request. The
scaffold does not define an ADK agent yet, so no Regulus plugin runs on it. For
an agent with the plugins running in an ADK `Runner`, see the
[ADK quickstart](adk-quickstart.md).

## One-line installer (after the next release)

!!! note
    The installer downloads the latest GitHub Release, currently v0.2.1. That
    jar's `regulus init` output does not build today (see the warning above).
    It is still fine for `regulus audit verify` and `regulus doctor`.

```bash
curl -fsSL https://raw.githubusercontent.com/esploro-group/regulus/main/install.sh | sh
```

What it does:

- Downloads the latest release jar to `~/.regulus/bin/regulus-cli.jar`.
- Drops a small shell wrapper at `~/.regulus/bin/regulus`.
- Prints the line you need to add to your shell profile:
  `export PATH="$HOME/.regulus/bin:$PATH"`.

Verify:

```bash
regulus --version
```

## Manual jar download

If you'd rather not pipe a script to `sh`:

1. Grab the latest release jar from
   <https://github.com/esploro-group/regulus/releases>.
2. Save it as `regulus-cli.jar`.
3. Run it with `java -jar regulus-cli.jar init my-agent ...`.

Optionally, drop a shell function in your profile:

```bash
regulus() { java -jar "$HOME/regulus-cli.jar" "$@"; }
```

## Through Gradle (after the plugin is published)

!!! note
    The `group.esploro.compliance` plugin is not on the Gradle Plugin Portal
    yet, so the snippet below will not resolve today. Use the CLI built from
    source instead.

Inside an existing Gradle project, apply the Regulus plugin and use the
equivalent task:

```kotlin
// build.gradle.kts
plugins {
    id("group.esploro.compliance") version "0.1.0"
}
```

Then:

```bash
./gradlew initRegulusAgent \
    -PagentName=my-agent \
    -Pprofiles=eu-ai-act,uk-gdpr,fca-sysc \
    -Pframeworks=nist-ai-rmf,iso-42001
```

Produces identical output to `regulus init`.

## Requirements

- **Java 21+** for both the CLI and the scaffolded projects.
- **Gradle** is required once to materialise the scaffolded project's
  wrapper: the scaffold's `gradlew` shim defers to your system `gradle`, so
  run `gradle wrapper` once after scaffolding. Without a system Gradle, copy
  `gradlew` and `gradle/` from a Regulus clone, as shown above.

## Uninstall

```bash
rm -rf ~/.regulus
# and remove the PATH line you added to your shell profile
```

## What next

- [ADK quickstart](adk-quickstart.md) — run the scaffolded agent.
- [Show me — the diff](../show-me.md) — what changes after `regulus init`.
- [CLI reference](../reference/cli.md) — every flag, every subcommand.
