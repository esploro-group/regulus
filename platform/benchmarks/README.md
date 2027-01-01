# Regulus per-call overhead

Run from the repository root with a 64-bit JDK 21 and the checked-in Gradle wrapper.
The first run needs access to the Gradle Plugin Portal and Maven Central unless the
dependencies are cached. Use a quiet machine on mains power and keep its power plan fixed.

```sh
./gradlew :platform:benchmarks:jmh
```

In PowerShell the equivalent command is

```powershell
.\gradlew.bat :platform:benchmarks:jmh
```

Each invocation runs all 11 cases and writes
`platform/benchmarks/build/results/jmh/baseline.json`. The task always runs, even
with the Gradle build cache enabled. Keep the raw report local because JMH records
the absolute path to the JVM. Ordinary `build` and `check` do not generate or run the harness.

For a quick fixture check, append `-PbenchmarkSmoke=true`. This writes `smoke.json`
alongside the full report (one fork, one 200 ms warm-up and one 200 ms measurement).
Check either report with Python 3.7+ using only the standard library.

```sh
python platform/benchmarks/verify.py --smoke
python platform/benchmarks/verify.py
```

The verifier checks cases, parameters, threads, timings, units, sample counts and
percentiles. Only the full verification prints replacement Markdown rows. Recheck
the machine details and comparisons whenever updating the table.

## Results

These are individual operation latencies. Each row uses JMH SampleTime and reports
the 50th and 99th percentiles from `primaryMetric.scorePercentiles` in microseconds
per call. Percentiles from separate workloads cannot be added to estimate agent latency.

| Operation | Input or profiles | Threads | Forks | Warm-up iterations × time | Measurement iterations × time | p50 µs/call | p99 µs/call |
|---|---|---:|---:|---|---|---:|---:|
| Chain append | One event | 1 | 2 | 3 × 1 s | 5 × 1 s | 1.400 | 3.500 |
| Chain append | One event | 8 | 2 | 3 × 1 s | 5 × 1 s | 3.300 | 21.280 |
| Chain append | One event | 32 | 2 | 3 × 1 s | 5 × 1 s | 3.400 | 14.000 |
| ADK redactor | 1 KiB | 1 | 2 | 3 × 1 s | 5 × 1 s | 121.088 | 215.808 |
| ADK redactor | 32 KiB | 1 | 2 | 3 × 1 s | 5 × 1 s | 3928.064 | 4898.652 |
| ADK redactor | 512 KiB | 1 | 2 | 3 × 1 s | 5 × 8 s | 57704.448 | 62310.318 |
| PiiPatternFilter | 1 KiB | 1 | 2 | 3 × 1 s | 5 × 1 s | 133.888 | 232.704 |
| PiiPatternFilter | 32 KiB | 1 | 2 | 3 × 1 s | 5 × 1 s | 4308.992 | 5265.736 |
| PiiPatternFilter | 512 KiB | 1 | 2 | 3 × 1 s | 5 × 8 s | 63963.136 | 68658.135 |
| Policy evaluation | 1 profile | 1 | 2 | 3 × 1 s | 5 × 1 s | 1.300 | 3.600 |
| Policy evaluation | 5 profiles | 1 | 2 | 3 × 1 s | 5 × 1 s | 3.500 | 14.288 |

### What changed with the workload?

- At 512 KiB the median was 57.70 ms for ADK and 63.96 ms for the filter, about
  477× and 478× their respective 1 KiB medians. The filter at 512 KiB had the
  highest p99 in the table (68.66 ms).
- Relative to one worker, median append time rose by 2.36× at eight threads and
  2.43× at 32. The p99 was lower at 32 than at eight in both runs. At p99.9 the
  order reversed, with 34.08 ms at 32 versus 11.14 ms at eight in the table run.
  A lower p99 alone does not establish that adding workers improves latency.
- Five profiles cost 2.69× as much at the median and 3.97× at p99 as one profile
  for this request. Profile count, distinct bindings and active rules all varied.

### Measurement conditions

- 23 December 2026 on Windows 11 Home Single Language (10.0.26300), Balanced power plan, mains power.
- Intel Core i7-11800H at 2.30 GHz, 8 physical cores, 16 logical processors, 16 GiB installed RAM.
- Amazon Corretto 21.0.4.7.1, OpenJDK 64-Bit Server VM 21.0.4+7-LTS, fork arguments `-Xms512m -Xmx512m`.
- Gradle 8.14, `me.champeau.jmh` 0.7.3, JMH 1.37. Base `39130b9e7602832d02bd8590609ec77ff3991e28`
  with this local benchmark module and its settings entry. No production changes.

The table uses the second of two complete runs on the same machine. The documented
command took 5 min 44 s with cached dependencies. The preceding run with
`--no-daemon` took 5 min 51 s. No other builds or tests ran during measurement.
The medians for 512 KiB changed from 55.25 to 57.70 ms (ADK) and from 66.13 to
63.96 ms (filter). Eight-thread append p99 changed from 19.07 to 21.28 µs.
These observations describe this machine and workload only.

The smoke run sampled only 3–4 calls per 512 KiB case, so those full measurements
use eight-second iterations. The table run recorded 1,386 ADK and 1,258 filter
samples at that size, leaving roughly 14 and 13 observations in the top 1%.
All other cases had at least 2,320 samples. Treat the long-input p99 estimates
as sensitive to occasional pauses. The measurements do not identify their cause.

## Redaction comparison (#350)

On 23 December 2026 we repeated the six redaction cases on the machine described
above (Core i7-11800H, 16 GiB, Windows 11, Corretto 21.0.4). The before column
uses production code from `56095df51c9483023456506402ee4817d4ae3d1d`. All runs
used the same inputs, one thread, two forks, three 1 s warm-ups and five measured
iterations per fork (8 s for 512 KiB, 1 s otherwise). JMH 1.37's GC profiler
reports allocated bytes per call (`gc.alloc.rate.norm`).

| Redactor | Input | Before p50 µs | After p50 µs | Before p99 µs | After p99 µs | Before B/call | After B/call |
|---|---|---:|---:|---:|---:|---:|---:|
| ADK | 1 KiB | 117.888 | 75.264 | 230.400 | 149.248 | 14,215 | 11,081 |
| ADK | 32 KiB | 3739.648 | 2338.816 | 4726.784 | 3156.132 | 309,234 | 209,750 |
| ADK | 512 KiB | 56557.568 | 34209.792 | 62360.781 | 38449.971 | 4,953,220 | 3,456,131 |
| PiiPatternFilter | 1 KiB | 133.376 | 125.184 | 256.256 | 236.288 | 33,507 | 18,745 |
| PiiPatternFilter | 32 KiB | 4521.984 | 3889.152 | 5536.973 | 5259.264 | 1,237,932 | 506,411 |
| PiiPatternFilter | 512 KiB | 65667.072 | 58654.720 | 71212.728 | 65794.867 | 19,851,588 | 8,055,601 |

### Buffer reuse alone

We first measured the filter with a single input-sized `StringBuilder` and
unchanged matching. A rule only copies the text if it replaces a match. Later
rules still see earlier replacements. This step did not change ADK.

| Input | p50 µs | p99 µs | B/call | Allocation reduction from baseline |
|---|---:|---:|---:|---:|
| 1 KiB | 130.304 | 253.952 | 21,849 | 34.8% |
| 32 KiB | 4317.184 | 5300.224 | 605,762 | 51.1% |
| 512 KiB | 60948.480 | 67617.423 | 9,644,950 | 51.4% |

The final version also skips text that cannot contain an ADK email address and
uses a precompiled date check in the shared account number validator. At 512 KiB the
filter allocated 18.93 MiB per call before the changes, 9.20 MiB with buffer
reuse and 7.68 MiB after both steps. ADK's median fell from 56.56 to 34.21 ms.
The 512 KiB comparisons have 1,222–2,329 samples per case. Treat small p99
differences with caution. For example, the two final 32 KiB filter forks
recorded p99 values of 4.81 and 6.23 ms.

To repeat the comparison, run the following at each revision from the repository
root and keep each report separately. For the buffer-only run, select
`'RedactionBenchmark.*\.pii$'` in place of `RedactionBenchmark`.

```sh
./gradlew :platform:benchmarks:jmhJar
java -jar platform/benchmarks/build/libs/benchmarks-*-jmh.jar RedactionBenchmark \
  -f 2 -wi 3 -w 1s -i 5 -t 1 -bm sample -tu us -jvmArgs "-Xms512m -Xmx512m" \
  -foe true -prof gc -rf json -rff platform/benchmarks/build/redaction.json
```

## What one call covers

### Audit append

Each iteration starts with one shared `HashChainAuditChain` (`Scope.Benchmark`).
All workers append the same immutable synthetic model-call event, including details
and metadata. This times lock acquisition, canonical JSON serialisation, hashing,
index and head updates and creation of the sealed event. The chain retains only its
head and next index between appends. JMH consumes the return value. Setup verifies
two linked events on a separate chain. Event construction, signing, persistence and
sink delivery are excluded.

### Redaction

One call processes one text string once. The ADK case uses the redactor returned by
`RegulusPrivacyPlugin` with all nine built-ins and a fresh token scope per call (eight when the results
above were measured, before `CARD_NUMBER` was added).
The other case uses all ten default rules of `PiiPatternFilter`, including its result
metadata. Debug logging is disabled. Neither includes callback envelopes, audit
recording, a second pass over a response, a model or network traffic.

Each 1,024-byte UTF-8 block repeats the same synthetic examples followed by ordinary
claims prose and a newline. Both paths mask a NINO, IBAN, BIC, sort code, account
number, test card number, postcode and email address. ADK also masks an NHS number. The
filter also masks a phone number and date of birth. Setup checks the byte
length, one match per enabled pattern per block and that the word `then` survives
immediately after a valid spaced IBAN. Repeated values reuse ADK tokens within a
pass. Match density and value diversity can affect other transcripts.

### Policy evaluation

Both cases call the one-shot `DefaultPolicyEngine.evaluate` on a precomposed profile
and the same synthetic model request with purpose `claims-triage`. The single
profile is `uk-gdpr`. The five-profile case adds `fca-sysc`, `pra-ss1-23`,
`pra-ss2-21` and `dora`. Setup checks 7 versus 25 distinct mechanisms, with 2
versus 3 applicable shipped rules. No rule matches, so both calls reach the
default allow after considering every rule. The timed method includes combining
controls, binding rules, creating the decider and evaluating the request.
Catalogue lookup, profile construction and initial policy resource loading happen
in setup. A prebuilt decider has a different cost.
