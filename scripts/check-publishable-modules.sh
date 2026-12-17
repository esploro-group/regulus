#!/usr/bin/env bash
# Fails if a Gradle container project (for example :platform or :platform:core)
# would be published. Container projects have no sources and must not reach
# Maven Central, because published artefacts cannot be removed.
set -u

# A Gradle failure must not look like "nothing to publish", so check its exit code.
if ! output=$(./gradlew --offline --dry-run publishToMavenLocal 2>&1); then
    echo "gradle dry-run failed:"
    echo "$output" | tail -n 20
    exit 2
fi

# Container tasks are named by project path made only of plain segments (no
# regulus- prefix), for example :platform:publishToMavenLocal or
# :platform:core:publishToMavenLocal. Leaf modules contain a hyphen and are allowed.
offending=$(echo "$output" | grep -E '^:platform(:[a-z]+)*:publishToMavenLocal' || true)

if [ -n "$offending" ]; then
    echo "container project would be published:"
    echo "$offending"
    exit 1
fi
echo "only leaf modules are publishable"
