# regllm eval fixture

`regllm-eval.json` has the shape of `regllm eval PREDICTIONS --records RECORDS --json`
(`regllm/evaluate.py`, `EvalReport.to_dict()`): an `overall` block, a `by_task` map of
score blocks, `scored` and `missing`. Tasks without a Yes/No answer carry `"verdict": null`.

To regenerate a real report with a regllm checkout:

```bash
make try
uv run regllm eval examples/try/predictions.jsonl --records out/try/records --json > regllm-eval.json
```

The committed fixture is a hand-written report in that format (11 scored records across the
five regllm tasks) so the Java module tests stay offline and deterministic.
