package group.esploro.regulus.benchmarks;

import group.esploro.regulus.adk.plugins.RedactionResult;
import group.esploro.regulus.adk.plugins.Redactor;
import group.esploro.regulus.adk.plugins.RegulusPrivacyPlugin;
import group.esploro.regulus.privacy.filter.PiiPatternFilter;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@BenchmarkMode(Mode.SampleTime)
@Measurement(time = 1)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public abstract class RedactionBenchmark {
    @State(Scope.Thread)
    public static class StandardInput extends RedactionBenchmark {
        @Param({"1", "32"})
        public int kib;

        @Setup
        public void prepare() {
            prepareTranscript(kib);
        }
    }

    // A one-second iteration gives too few observations for the long transcript's tail.
    @State(Scope.Thread)
    @Measurement(time = 8)
    public static class LargeInput extends RedactionBenchmark {
        @Param({"512"})
        public int kib;

        @Setup
        public void prepare() {
            prepareTranscript(kib);
        }
    }

    private String text;
    private Redactor redactor;
    private PiiPatternFilter filter;

    void prepareTranscript(int kib) {
        String examples = "Check BE68 5390 0754 7034 then confirm BARCGB22, 12-34-56, 31926819. "
                + "Reference AB123456C, SW1A 1AA, test@example.org, NHS 943 476 5919. "
                + "Test card 4111 1111 1111 1111, phone 07700 900123, date 01/02/1990. ";
        String prose = "The agent reviewed the claim and asked for the latest statement. ";
        String block = (examples + prose.repeat(16)).substring(0, 1023) + "\n";
        text = block.repeat(kib);
        var patterns = RegulusPrivacyPlugin.BuiltInPattern.values();
        redactor = RegulusPrivacyPlugin.withPatterns(patterns).build().redactor();
        filter = new PiiPatternFilter();

        var adkResult = adk();
        var filterResult = pii();
        var counts = filterResult.redactedFields().stream()
                .collect(Collectors.groupingBy(field -> field.path(), Collectors.counting()));
        if (text.getBytes(StandardCharsets.UTF_8).length != kib * 1024
                || adkResult.counts().size() != patterns.length
                || adkResult.counts().values().stream().anyMatch(n -> n != kib)
                || !adkResult.text().contains("<IBAN_1> then")
                || !Integer.valueOf(counts.size()).equals(filterResult.metadata().get("patternsChecked"))
                || counts.values().stream().anyMatch(n -> n != kib)
                || !filterResult.redactedContent().contains("[IBAN:redacted] then")) {
            throw new IllegalStateException("Expected one match per pattern per KiB and intact trailing text. ADK "
                    + adkResult.counts() + ", filter " + counts);
        }
    }

    @Benchmark
    public RedactionResult adk() {
        return redactor.redact(text);
    }

    @Benchmark
    public group.esploro.regulus.privacy.model.RedactionResult pii() {
        return filter.redact(text);
    }
}
