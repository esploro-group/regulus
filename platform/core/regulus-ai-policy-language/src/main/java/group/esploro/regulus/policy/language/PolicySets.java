package group.esploro.regulus.policy.language;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.Construct;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reads, validates and merges Regulus policy YAML documents.
 *
 * <p>The reader is strict: unknown keys, duplicate YAML keys, missing required fields,
 * unknown effects and invalid identifiers are rejected with a message naming the location,
 * so a typo fails the build or CLI run instead of silently changing a decision.
 */
public final class PolicySets {

    private static final Set<String> ROOT_KEYS = Set.of("apiVersion", "kind", "metadata", "spec");
    private static final Set<String> METADATA_KEYS = Set.of("id", "version", "title");
    private static final Set<String> SPEC_KEYS = Set.of("rules");
    private static final Set<String> RULE_KEYS = Set.of("id", "description", "mechanism", "clause", "when", "then");
    private static final Set<String> MATCH_KEYS =
            Set.of("tenant", "jurisdiction", "purpose", "target", "claims", "attributes", "args");
    private static final Set<String> TARGET_KEYS = Set.of("kind", "id");
    private static final Set<String> OUTCOME_KEYS = Set.of("effect", "code", "reason");
    private static final Set<String> NUMERIC_OPERATORS = Set.of("gt", "gte", "lt", "lte", "between");

    /**
     * An unquoted scalar that SnakeYAML resolved to a boolean or a number. We keep the
     * original text so an identifier typo such as {@code jurisdiction: NO} can be reported
     * with the exact spelling and a quoting hint, instead of the resolved {@code false}.
     */
    private record YamlScalar(String text, boolean bool, boolean number, String canonical) {
        boolean isBoolean() {
            return bool;
        }

        boolean isNumber() {
            return number;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    /**
     * Keeps the original text of plain booleans and numbers (YAML 1.1 reads {@code NO} as
     * {@code false} and {@code 010} as octal {@code 8}); quoted strings still arrive as
     * plain {@link String} values and need no special handling.
     */
    private static final class PolicyConstructor extends SafeConstructor {
        PolicyConstructor(LoaderOptions options) {
            super(options);
            // Keep SnakeYAML's own constructors so attribute numbers can be canonicalised
            // exactly as the adapters spell them (String.valueOf / Double.toString).
            Construct nativeInt = this.yamlConstructors.get(Tag.INT);
            Construct nativeFloat = this.yamlConstructors.get(Tag.FLOAT);
            Construct keepText = new Construct() {
                @Override
                public Object construct(Node node) {
                    ScalarNode scalar = (ScalarNode) node;
                    Tag tag = scalar.getTag();
                    boolean bool = Tag.BOOL.equals(tag);
                    boolean number = Tag.INT.equals(tag) || Tag.FLOAT.equals(tag);
                    String canonical = null;
                    if (number) {
                        Object resolved = (Tag.FLOAT.equals(tag) ? nativeFloat : nativeInt).construct(node);
                        canonical = String.valueOf(resolved);
                    }
                    return new YamlScalar(scalar.getValue(), bool, number, canonical);
                }

                @Override
                public void construct2ndStep(Node node, Object object) {
                    // scalars have no second step
                }
            };
            this.yamlConstructors.put(Tag.BOOL, keepText);
            this.yamlConstructors.put(Tag.INT, keepText);
            this.yamlConstructors.put(Tag.FLOAT, keepText);
        }
    }

    private PolicySets() {
    }

    /** Parses a policy document from a YAML string. */
    public static PolicySet parse(String yaml) {
        Objects.requireNonNull(yaml, "yaml");
        return parse(new StringReader(yaml));
    }

    /** Parses a policy document from a reader. The reader is not closed. */
    public static PolicySet parse(Reader reader) {
        Objects.requireNonNull(reader, "reader");
        Object loaded;
        try {
            loaded = newYaml().load(reader);
        } catch (YAMLException e) {
            throw new PolicyParseException("invalid YAML: " + e.getMessage(), e);
        }
        try {
            return fromTree(loaded);
        } catch (PolicyParseException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new PolicyParseException(e.getMessage(), e);
        }
    }

    /** Parses a policy document from a file. */
    public static PolicySet parse(Path file) {
        Objects.requireNonNull(file, "file");
        String text = readFile(file);
        try {
            return parse(text);
        } catch (PolicyParseException e) {
            throw new PolicyParseException(file + ": " + e.getMessage(), e);
        }
    }

    /**
     * Parses a policy file, or every {@code *.yaml} / {@code *.yml} file under a directory
     * (recursively, in path order).
     *
     * @throws PolicyParseException when the path does not exist, contains no policy files,
     *                              any file fails validation or two files define the same rule id
     */
    public static List<PolicySet> parseAll(Path fileOrDirectory) {
        Objects.requireNonNull(fileOrDirectory, "fileOrDirectory");
        if (!Files.exists(fileOrDirectory)) {
            throw new PolicyParseException(fileOrDirectory + ": path does not exist");
        }
        if (Files.isRegularFile(fileOrDirectory)) {
            return List.of(parse(fileOrDirectory));
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(fileOrDirectory)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(PolicySets::isYaml)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new PolicyParseException(fileOrDirectory + ": cannot list directory: " + e.getMessage(), e);
        }
        if (files.isEmpty()) {
            throw new PolicyParseException(
                    fileOrDirectory + ": no policy files (*.yaml, *.yml) found under this directory");
        }
        List<PolicySet> sets = new ArrayList<>(files.size());
        Map<String, Path> ruleSources = new LinkedHashMap<>();
        for (Path file : files) {
            PolicySet set = parse(file);
            for (PolicyRule rule : set.rules()) {
                Path previous = ruleSources.putIfAbsent(rule.id(), file);
                if (previous != null) {
                    throw new PolicyParseException("duplicate rule id '" + rule.id() + "' in " + file
                            + " (first defined in " + previous + ")");
                }
            }
            sets.add(set);
        }
        return sets;
    }

    /**
     * Parses a classpath resource, for example {@code /policies/builtin-policy.yaml}.
     *
     * @throws PolicyParseException when the resource is missing or invalid
     */
    public static PolicySet parseResource(String resource) {
        Objects.requireNonNull(resource, "resource");
        InputStream in = PolicySets.class.getResourceAsStream(resource);
        if (in == null) {
            throw new PolicyParseException(resource + ": classpath resource not found");
        }
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return parse(reader);
        } catch (IOException e) {
            throw new PolicyParseException(resource + ": cannot read resource: " + e.getMessage(), e);
        } catch (PolicyParseException e) {
            throw new PolicyParseException(resource + ": " + e.getMessage(), e);
        }
    }

    /**
     * Merges policy sets into one ordered set: rules keep their relative order and rule ids
     * must be unique across all sets. A single set is returned unchanged.
     */
    public static PolicySet merge(List<PolicySet> sets) {
        Objects.requireNonNull(sets, "sets");
        if (sets.isEmpty()) {
            throw new IllegalArgumentException("no policy sets to merge");
        }
        if (sets.size() == 1) {
            return sets.get(0);
        }
        List<PolicyRule> rules = new ArrayList<>();
        for (PolicySet set : sets) {
            rules.addAll(Objects.requireNonNull(set, "set").rules());
        }
        String id = sets.stream().map(PolicySet::id).collect(Collectors.joining("+"));
        String version = sets.stream().map(PolicySet::version).collect(Collectors.joining("+"));
        String title = sets.stream().map(PolicySet::title).filter(t -> !t.isBlank())
                .collect(Collectors.joining(" + "));
        try {
            return new PolicySet(PolicySet.API_VERSION, id, version, title, rules);
        } catch (IllegalArgumentException e) {
            throw new PolicyParseException("cannot merge policy sets: " + e.getMessage(), e);
        }
    }

    private static Yaml newYaml() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        return new Yaml(new PolicyConstructor(options));
    }

    private static String readFile(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new PolicyParseException(file + ": cannot read file: " + e.getMessage(), e);
        }
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".yaml") || name.endsWith(".yml");
    }

    @SuppressWarnings("unchecked")
    private static PolicySet fromTree(Object loaded) {
        Map<String, Object> root = map(loaded, "$");
        rejectUnknown(root, ROOT_KEYS, "$");

        String apiVersion = requiredText(root, "apiVersion", "$");
        if (!PolicySet.API_VERSION.equals(apiVersion)) {
            throw new PolicyParseException("$.apiVersion: unsupported value '" + apiVersion
                    + "' (expected " + PolicySet.API_VERSION + ")");
        }
        String kind = requiredText(root, "kind", "$");
        if (!"PolicySet".equals(kind)) {
            throw new PolicyParseException("$.kind: unsupported value '" + kind + "' (expected PolicySet)");
        }

        Map<String, Object> metadata = requiredMap(root, "metadata", "$");
        rejectUnknown(metadata, METADATA_KEYS, "metadata");
        String id = requiredText(metadata, "id", "metadata");
        String version = scalarText(required(metadata, "version", "metadata"), "metadata.version");
        String title = optionalText(metadata, "title", "metadata");

        Map<String, Object> spec = requiredMap(root, "spec", "$");
        rejectUnknown(spec, SPEC_KEYS, "spec");
        List<Object> rulesTree = requiredList(spec, "rules", "spec");
        if (rulesTree.isEmpty()) {
            throw new PolicyParseException("spec.rules: a policy set needs at least one rule");
        }

        List<PolicyRule> rules = new ArrayList<>(rulesTree.size());
        for (int i = 0; i < rulesTree.size(); i++) {
            String where = "spec.rules[" + i + "]";
            Object rawRule = rulesTree.get(i);
            String ruleId = rawRule instanceof Map<?, ?> m ? String.valueOf(m.get("id")) : null;
            try {
                rules.add(rule(ruleId, rawRule, where));
            } catch (PolicyParseException e) {
                throw e;
            } catch (IllegalArgumentException e) {
                String label = ruleId == null || "null".equals(ruleId) ? where : where + " ('" + ruleId + "')";
                throw new PolicyParseException(label + ": " + e.getMessage(), e);
            }
        }
        try {
            return new PolicySet(apiVersion, id, version, title, rules);
        } catch (IllegalArgumentException e) {
            throw new PolicyParseException(e.getMessage(), e);
        }
    }

    private static PolicyRule rule(String ruleId, Object rawRule, String where) {
        Map<String, Object> tree = map(rawRule, where);
        String label = ruleId == null || !(rawRule instanceof Map<?, ?> m && m.get("id") instanceof String)
                ? where : where + " ('" + ruleId + "')";
        if (tree.containsKey("id") && !(tree.get("id") instanceof String)) {
            throw new PolicyParseException(label + ".id: must be a string");
        }
        rejectUnknown(tree, RULE_KEYS, label);

        String id = requiredText(tree, "id", label);
        String description = optionalText(tree, "description", label);
        String mechanism = optionalText(tree, "mechanism", label);
        String clause = optionalText(tree, "clause", label);

        RuleMatch when = RuleMatch.ANY;
        if (tree.containsKey("when")) {
            Map<String, Object> whenTree = map(tree.get("when"), label + ".when");
            when = match(whenTree, label + ".when");
        }

        Map<String, Object> thenTree = requiredMap(tree, "then", label);
        rejectUnknown(thenTree, OUTCOME_KEYS, label + ".then");
        String effectName = requiredText(thenTree, "effect", label + ".then");
        Effect effect;
        try {
            effect = Effect.fromYaml(effectName);
        } catch (IllegalArgumentException e) {
            throw new PolicyParseException(label + ".then.effect: " + e.getMessage());
        }
        String code = optionalText(thenTree, "code", label + ".then");
        String reason = optionalText(thenTree, "reason", label + ".then");
        PolicyOutcome outcome = new PolicyOutcome(effect, code, reason);
        return new PolicyRule(id, description, mechanism, clause, when, outcome);
    }

    private static RuleMatch match(Map<String, Object> tree, String where) {
        rejectUnknown(tree, MATCH_KEYS, where);
        ValueCondition tenant = condition(tree, "tenant", where);
        ValueCondition jurisdiction = condition(tree, "jurisdiction", where);
        ValueCondition purpose = condition(tree, "purpose", where);

        ValueCondition targetKind = null;
        ValueCondition targetId = null;
        if (tree.containsKey("target")) {
            Map<String, Object> target = map(tree.get("target"), where + ".target");
            rejectUnknown(target, TARGET_KEYS, where + ".target");
            targetKind = condition(target, "kind", where + ".target");
            targetId = condition(target, "id", where + ".target");
        }

        Map<String, ValueCondition> claims = conditions(tree.get("claims"), where + ".claims", true);
        Map<String, ValueCondition> attributes = conditions(tree.get("attributes"), where + ".attributes", false);
        Map<String, Condition> args = argConditions(tree.get("args"), where + ".args");
        return new RuleMatch(tenant, jurisdiction, purpose, targetKind, targetId, claims, attributes, args);
    }

    private static Map<String, Condition> argConditions(Object raw, String where) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, Condition> out = new LinkedHashMap<>();
        flattenArgConditions(map(raw, where), "", where, out);
        return out;
    }

    private static void flattenArgConditions(Map<String, Object> tree, String prefix, String where,
                                             Map<String, Condition> out) {
        tree.forEach((name, value) -> {
            if (name.isBlank()) {
                throw new PolicyParseException(where + ": argument name must not be blank");
            }
            String path = prefix.isEmpty() ? name : prefix + "." + name;
            String at = where + "." + name;
            if (value instanceof Map<?, ?>) {
                Map<String, Object> nested = map(value, at);
                if (nested.isEmpty()) {
                    throw new PolicyParseException(at
                            + ": condition map must contain absent or a numeric operator"
                            + " (gt, gte, lt, lte, between)");
                }
                if (nested.containsKey("absent")) {
                    rejectUnknown(nested, Set.of("absent"), at);
                    out.put(path, missingCondition(nested.get("absent"), at));
                    return;
                }
                boolean allOperators = nested.keySet().stream().allMatch(NUMERIC_OPERATORS::contains);
                if (allOperators) {
                    out.put(path, numericCondition(nested, at));
                    return;
                }
                if (nested.keySet().stream().anyMatch(NUMERIC_OPERATORS::contains)) {
                    throw new PolicyParseException(at
                            + ": cannot mix numeric operators with nested argument names");
                }
                flattenArgConditions(nested, path, at, out);
                return;
            }
            if (value == null) {
                throw new PolicyParseException(at + ": condition must not be null");
            }
            out.put(path, valueCondition(value, at, false));
        });
    }

    private static NumericCondition numericCondition(Map<String, Object> tree, String where) {
        if (tree.isEmpty()) {
            throw new PolicyParseException(where
                    + ": condition map must contain absent or a numeric operator (gt, gte, lt, lte, between)");
        }
        rejectUnknown(tree, NUMERIC_OPERATORS, where);
        List<NumericCondition.Comparison> comparisons = new ArrayList<>();
        for (String op : List.of("gt", "gte", "lt", "lte")) {
            if (tree.containsKey(op)) {
                comparisons.add(new NumericCondition.Comparison(NumericCondition.Operator.fromYaml(op),
                        number(tree.get(op), where + "." + op), null));
            }
        }
        if (tree.containsKey("between")) {
            Object bound = tree.get("between");
            if (!(bound instanceof List<?> list) || list.size() != 2) {
                throw new PolicyParseException(
                        where + ".between: expected a list of two numbers [lower, upper]");
            }
            comparisons.add(new NumericCondition.Comparison(NumericCondition.Operator.BETWEEN,
                    number(list.get(0), where + ".between[0]"),
                    number(list.get(1), where + ".between[1]")));
        }
        try {
            return new NumericCondition(comparisons);
        } catch (IllegalArgumentException e) {
            throw new PolicyParseException(where + ": " + e.getMessage(), e);
        }
    }

    private static BigDecimal number(Object raw, String where) {
        if (raw instanceof YamlScalar ys) {
            if (!ys.isNumber()) {
                throw new PolicyParseException(where + ": expected a number, got '" + ys.text() + "'");
            }
            return new BigDecimal(ys.canonical());
        }
        if (raw instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        if (raw instanceof String text) {
            BigDecimal parsed = NumericCondition.parse(text);
            if (parsed != null) {
                return parsed;
            }
        }
        throw new PolicyParseException(where + ": expected a number");
    }

    private static ValueCondition missingCondition(Object absent, String where) {
        boolean isTrue = Boolean.TRUE.equals(absent)
                || (absent instanceof YamlScalar ys && ys.isBoolean()
                    && "true".equalsIgnoreCase(ys.text()));
        if (!isTrue) {
            throw new PolicyParseException(
                    where + ".absent: must be true (a condition cannot assert presence)");
        }
        return ValueCondition.missing();
    }

    private static Map<String, ValueCondition> conditions(Object raw, String where, boolean identifier) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, Object> tree = map(raw, where);
        Map<String, ValueCondition> out = new LinkedHashMap<>();
        tree.forEach((name, value) -> {
            if (name.isBlank()) {
                throw new PolicyParseException(where + ": name must not be blank");
            }
            out.put(name, valueCondition(value, where + "." + name, identifier));
        });
        return out;
    }

    private static ValueCondition condition(Map<String, Object> tree, String key, String where) {
        return tree.containsKey(key) ? valueCondition(tree.get(key), where + "." + key, true) : null;
    }

    private static ValueCondition valueCondition(Object raw, String where, boolean identifier) {
        if (raw instanceof String || raw instanceof YamlScalar
                || raw instanceof Number || raw instanceof Boolean) {
            String text = scalarText(raw, where, identifier);
            if (text.isBlank()) {
                throw new PolicyParseException(where + ": condition value must not be blank");
            }
            return ValueCondition.anyOf(List.of(text));
        }
        if (raw instanceof List<?> list) {
            if (list.isEmpty()) {
                throw new PolicyParseException(where + ": condition list must not be empty");
            }
            List<String> values = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                if (!(item instanceof String || item instanceof YamlScalar
                        || item instanceof Number || item instanceof Boolean)) {
                    throw new PolicyParseException(
                            where + "[" + i + "]: condition values must be strings, numbers or booleans");
                }
                String text = scalarText(item, where + "[" + i + "]", identifier);
                if (text.isBlank()) {
                    throw new PolicyParseException(where + "[" + i + "]: condition value must not be blank");
                }
                values.add(text);
            }
            return ValueCondition.anyOf(values);
        }
        if (raw instanceof Map<?, ?>) {
            Map<String, Object> tree = map(raw, where);
            rejectUnknown(tree, Set.of("absent"), where);
            if (!tree.containsKey("absent")) {
                throw new PolicyParseException(
                        where + ": condition map must contain absent (expected value, list or {absent: true})");
            }
            return missingCondition(tree.get("absent"), where);
        }
        throw new PolicyParseException(
                where + ": condition must be a value, a list of values or {absent: true}");
    }

    private static Object required(Map<String, Object> tree, String key, String where) {
        Object value = tree.get(key);
        if (value == null) {
            throw new PolicyParseException(where + "." + key + ": is required");
        }
        return value;
    }

    private static String requiredText(Map<String, Object> tree, String key, String where) {
        String text = scalarText(required(tree, key, where), where + "." + key);
        if (text.isBlank()) {
            throw new PolicyParseException(where + "." + key + ": must not be blank");
        }
        return text;
    }

    private static String optionalText(Map<String, Object> tree, String key, String where) {
        Object value = tree.get(key);
        return value == null ? null : scalarText(value, where + "." + key);
    }

    /**
     * Metadata/text scalar: an unquoted YAML boolean or number is still accepted as its
     * original text (e.g. {@code version: 2} becomes {@code "2"}), preserving existing
     * behaviour for non-identifier fields.
     */
    private static String scalarText(Object value, String where) {
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof YamlScalar ys) {
            return ys.text();
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        throw new PolicyParseException(where + ": must be a string, number or boolean (quote dates and versions)");
    }

    /**
     * Condition scalar. Identifiers (tenant, jurisdiction, purpose, target, claim values)
     * must be quoted strings: an unquoted YAML 1.1 boolean ({@code NO}, {@code yes}) or
     * number ({@code 010}, {@code 1e6}) is rejected with a quoting hint. Attributes keep
     * accepting {@code true}/{@code false} but reject other YAML 1.1 boolean spellings and
     * numbers with a leading zero.
     */
    private static String scalarText(Object value, String where, boolean identifier) {
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof YamlScalar ys) {
            if (identifier) {
                String kind = ys.isBoolean() ? "a boolean" : "a number";
                throw new PolicyParseException(where + ": " + ys.text() + " was read as " + kind
                        + "; quote it (\"" + ys.text() + "\")");
            }
            // attributes: only true/false are valid booleans; reject yes/no/on/off and the like
            if (ys.isBoolean()) {
                String raw = ys.text();
                if (!"true".equalsIgnoreCase(raw) && !"false".equalsIgnoreCase(raw)) {
                    throw new PolicyParseException(where + ": " + raw
                            + " is a YAML boolean; use true or false, or quote the value");
                }
                return raw.toLowerCase(Locale.ROOT);
            }
            // attributes: reject numbers written with a leading zero (YAML 1.1 octal)
            String raw = ys.text();
            String unsigned = raw.startsWith("-") || raw.startsWith("+") ? raw.substring(1) : raw;
            if (unsigned.length() > 1 && unsigned.charAt(0) == '0'
                    && unsigned.charAt(1) >= '0' && unsigned.charAt(1) <= '9') {
                throw new PolicyParseException(where + ": " + raw
                        + " was read as a number with a leading zero; quote the value");
            }
            // Canonicalise the number the way the adapters spell it, so a policy value keeps
            // matching after parsing (1.50 -> 1.5, 1e3 -> 1000.0, +5 -> 5, 1_000 -> 1000).
            return ys.canonical();
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        throw new PolicyParseException(where + ": must be a string, number or boolean (quote dates and versions)");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object raw, String where) {
        if (!(raw instanceof Map<?, ?> rawMap)) {
            throw new PolicyParseException(where + ": must be a mapping");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new PolicyParseException(where + ": keys must be strings, found '" + entry.getKey() + "'");
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requiredMap(Map<String, Object> tree, String key, String where) {
        return map(required(tree, key, where), where + "." + key);
    }

    private static List<Object> requiredList(Map<String, Object> tree, String key, String where) {
        Object value = required(tree, key, where);
        if (!(value instanceof List<?> list)) {
            throw new PolicyParseException(where + "." + key + ": must be a list");
        }
        return new ArrayList<>(list);
    }

    private static void rejectUnknown(Map<String, Object> tree, Set<String> allowed, String where) {
        for (String key : tree.keySet()) {
            if (!allowed.contains(key)) {
                throw new PolicyParseException(where + ": unknown key '" + key + "' (allowed: "
                        + String.join(", ", allowed.stream().sorted().toList()) + ")");
            }
        }
    }
}
