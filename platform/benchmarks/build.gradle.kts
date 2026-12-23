plugins {
    id("me.champeau.jmh") version "0.7.3"
}

dependencies {
    jmh(project(":platform:core:regulus-ai-adk-plugins"))
}

val smoke = providers.gradleProperty("benchmarkSmoke").orNull.toBoolean()
val report = if (smoke) "smoke.json" else "baseline.json"

jmh {
    jmhVersion.set("1.37")
    includeTests.set(false)
    failOnError.set(true)
    fork.set(if (smoke) 1 else 2)
    warmupIterations.set(if (smoke) 1 else 3)
    iterations.set(if (smoke) 1 else 5)
    warmup.set(if (smoke) "200ms" else "1s")
    // Full runs honour the per-workload measurement times on the benchmarks.
    if (smoke) timeOnIteration.set("200ms")
    jvmArgs.set(listOf("-Xms512m", "-Xmx512m"))
    resultFormat.set("JSON")
    resultsFile.set(layout.buildDirectory.file("results/jmh/$report"))
    duplicateClassesStrategy.set(DuplicatesStrategy.EXCLUDE)
}

tasks.named<Jar>("jmhJar") {
    // The ADK runtime and its transitive dependencies exceed the ZIP entry limit.
    isZip64 = true
}

tasks.named("jmh") {
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Timings depend on the current machine") { true }
}
