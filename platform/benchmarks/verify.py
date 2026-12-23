"""Validate a JMH report and print Markdown rows for the baseline."""
import argparse
import json
import math
import sys
from pathlib import Path

REPORTS = Path(__file__).parent / "build/results/jmh"
CASES = {
    **{(f"AuditBenchmark.append{n}", n, ()): ("Chain append", "One event") for n in (1, 8, 32)},
    **{(f"{group}.{method}", 1, (("kib", str(k)),)): (name, f"{k} KiB")
       for method, name in (("adk", "ADK redactor"), ("pii", "PiiPatternFilter"))
       for group, k in (("StandardInput", 1), ("StandardInput", 32), ("LargeInput", 512))},
    **{("PolicyBenchmark.evaluate", 1, (("profiles", str(n)),)): ("Policy evaluation", f"{n} profile" + ("s" if n > 1 else ""))
       for n in (1, 5)},
}


def verify(rows, smoke):
    results = {}
    for row in rows:
        name = ".".join(row["benchmark"].split(".")[-2:])
        case = (name, row["threads"], tuple(sorted(row.get("params", {}).items())))
        if case not in CASES or case in results:
            raise ValueError(f"Unexpected or duplicate case {case}")
        metric = row["primaryMetric"]
        settings = tuple(row[k] for k in ("forks", "warmupIterations", "warmupTime", "measurementIterations", "measurementTime"))
        duration = "8 s" if name.startswith("LargeInput.") else "1 s"
        expected = (1, 1, "200 ms", 1, "200 ms") if smoke else (2, 3, "1 s", 5, duration)
        if (settings != expected or row["mode"] != "sample" or metric["scoreUnit"] != "us/op"
                or row["warmupBatchSize"] != 1 or row["measurementBatchSize"] != 1):
            raise ValueError(f"Unexpected settings for {case}: {settings}, {row['mode']}, {metric['scoreUnit']}")
        percentiles = {float(k): float(v) for k, v in metric["scorePercentiles"].items()}
        p50, p99 = percentiles[50], percentiles[99]
        if not (0 < p50 <= p99 and math.isfinite(p99)):
            raise ValueError(f"Invalid percentiles for {case}")
        forks, warm, wt, measured, mt = settings
        histograms = metric["rawDataHistogram"]
        if len(histograms) != forks or any(len(f) != measured for f in histograms):
            raise ValueError(f"Incomplete run for {case}")
        counts = [sum(count for _, count in iteration) for fork in histograms for iteration in fork]
        if min(counts) <= 0:
            raise ValueError(f"Empty iteration for {case}")
        operation, size = CASES[case]
        print(f"{name} {size}: {sum(counts)} samples", file=sys.stderr)
        results[case] = (f"| {operation} | {size} | {row['threads']} | {forks} | {warm} × {wt} | "
                         f"{measured} × {mt} | {p50:.3f} | {p99:.3f} |")
    if results.keys() != CASES.keys():
        raise ValueError(f"Missing cases: {CASES.keys() - results.keys()}")
    if not smoke:
        for case in CASES:
            print(results[case])


if __name__ == "__main__":
    # Keep the multiplication sign intact when redirecting rows on Windows.
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--smoke", action="store_true", help="check the short run without producing baseline rows")
    args = parser.parse_args()
    path = REPORTS / ("smoke.json" if args.smoke else "baseline.json")
    try:
        verify(json.loads(path.read_text(encoding="utf-8")), args.smoke)
    except (OSError, KeyError, TypeError, ValueError) as error:
        sys.exit(f"Invalid {path.name}: {error}")
