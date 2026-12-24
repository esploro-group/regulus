package group.esploro.regulus.policy.language;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicySetsTest {

    private static final String VALID = """
            apiVersion: regulus.esploro.io/v1
            kind: PolicySet
            metadata:
              id: acme-credit-policy
              version: "2026.12.1"
              title: Acme credit decision policy
            spec:
              rules:
                - id: uk-credit-decision-only
                  description: Only UK tenants may run the credit decision tool for CREDIT_DECISION.
                  clause: "UK GDPR Art. 5(1)(b)"
                  when:
                    tenant: [acme-uk, acme-holding]
                    jurisdiction: UK
                    purpose: CREDIT_DECISION
                    target:
                      kind: tool
                      id: credit_decision
                    claims:
                      roles: [credit-officer, approver]
                      principal_type: HUMAN
                    attributes:
                      channel: branch
                  then:
                    effect: block
                    code: outside_uk_credit_policy
                    reason: Credit decisions are restricted to UK credit officers.
                - id: model-not-customer-facing
                  clause: "FCA Consumer Duty FG22/5"
                  when:
                    target:
                      kind: model
                      id: gemini-2.5-pro
                    attributes:
                      customer_facing: "true"
                  then:
                    effect: require_confirmation
                    code: customer_facing_model
                    reason: Customer-facing output from this model needs human sign-off.
                - id: allow-uk-support
                  clause: "UK GDPR Art. 6(1)(f)"
                  when:
                    purpose: CUSTOMER_SUPPORT
                  then:
                    effect: allow
                    code: uk_support
                    reason: Support calls are allowed with a recorded lawful basis.
            """;

    @Test
    void parsesAFullPolicyDocument() {
        PolicySet set = PolicySets.parse(VALID);

        assertThat(set.apiVersion()).isEqualTo(PolicySet.API_VERSION);
        assertThat(set.id()).isEqualTo("acme-credit-policy");
        assertThat(set.version()).isEqualTo("2026.12.1");
        assertThat(set.title()).isEqualTo("Acme credit decision policy");
        assertThat(set.rules()).hasSize(3);

        PolicyRule first = set.rules().get(0);
        assertThat(first.id()).isEqualTo("uk-credit-decision-only");
        assertThat(first.clause()).isEqualTo("UK GDPR Art. 5(1)(b)");
        assertThat(first.when().tenant().anyOf()).containsExactlyInAnyOrder("acme-uk", "acme-holding");
        assertThat(first.when().jurisdiction().anyOf()).containsExactly("UK");
        assertThat(first.when().purpose().anyOf()).containsExactly("CREDIT_DECISION");
        assertThat(first.when().targetKind().anyOf()).containsExactly("tool");
        assertThat(first.when().targetId().anyOf()).containsExactly("credit_decision");
        assertThat(first.when().claims()).containsOnlyKeys("roles", "principal_type");
        assertThat(first.when().claims().get("roles").anyOf())
                .containsExactlyInAnyOrder("credit-officer", "approver");
        assertThat(first.when().attributes()).containsOnlyKeys("channel");
        assertThat(first.when().attributes().get("channel").anyOf()).containsExactly("branch");
        assertThat(first.then().effect()).isEqualTo(Effect.BLOCK);
        assertThat(first.then().code()).isEqualTo("outside_uk_credit_policy");
        assertThat(first.then().reason()).isEqualTo("Credit decisions are restricted to UK credit officers.");

        assertThat(set.rules().get(1).then().effect()).isEqualTo(Effect.REQUIRE_CONFIRMATION);
        assertThat(set.rules().get(2).then().effect()).isEqualTo(Effect.ALLOW);
        assertThat(set.rulesById()).containsOnlyKeys(
                "uk-credit-decision-only", "model-not-customer-facing", "allow-uk-support");
    }

    @Test
    void rejectsUnquotedYaml11BooleansAndNumbersInIdentifierFields() {
        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("jurisdiction: NO")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("rules[0] ('r').when.jurisdiction")
                .hasMessageContaining("NO was read as a boolean; quote it (\"NO\")");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("tenant: yes")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("yes was read as a boolean");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("jurisdiction: [SE, NO]")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("NO was read as a boolean; quote it (\"NO\")");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("attributes:\n  tier: 010")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("leading zero");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("claims:\n  count: 1e6")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("was read as a number");
    }

    @Test
    void aQuotedNorwayJurisdictionMatches() {
        PolicySet set = PolicySets.parse(ruleWithWhen("jurisdiction: \"NO\""));
        assertThat(set.rules().get(0).when().jurisdiction().anyOf()).containsExactly("NO");
    }

    @Test
    void attributesKeepTrueFalseAndRejectOtherYamlBooleans() {
        PolicySet set = PolicySets.parse(ruleWithWhen("attributes:\n  active: true\n  archived: FALSE"));
        assertThat(set.rules().get(0).when().attributes().get("active").anyOf()).containsExactly("true");
        assertThat(set.rules().get(0).when().attributes().get("archived").anyOf()).containsExactly("false");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("attributes:\n  active: yes")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("is a YAML boolean; use true or false");
    }

    @Test
    void attributeNumbersAreCanonicalisedToMatchAdapterSpellings() {
        PolicySet set = PolicySets.parse(ruleWithWhen(
                "attributes:\n  ratio: 1.50\n  exposure: 1e3\n  offset: +5\n  total: 1_000"));
        var attrs = set.rules().get(0).when().attributes();
        // The policy spells these 1.50/1e3/+5/1_000; the adapters send the canonical forms.
        assertThat(attrs.get("ratio").anyOf()).containsExactly("1.5");
        assertThat(attrs.get("exposure").anyOf()).containsExactly("1000.0");
        assertThat(attrs.get("offset").anyOf()).containsExactly("5");
        assertThat(attrs.get("total").anyOf()).containsExactly("1000");
    }

    @Test
    void acceptsScalarNumbersAndBooleansAsConditionValues() {
        PolicySet set = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: scalar-values
                  version: 2
                spec:
                  rules:
                    - id: flag
                      clause: "internal policy"
                      when:
                        attributes:
                          amount: 1000
                          high_risk: true
                      then:
                        effect: block
                        code: flagged
                        reason: Flagged.
                """);

        assertThat(set.version()).isEqualTo("2");
        PolicyRule rule = set.rules().get(0);
        assertThat(rule.when().attributes().get("amount").anyOf()).containsExactly("1000");
        assertThat(rule.when().attributes().get("high_risk").anyOf()).containsExactly("true");
        assertThat(rule.when().tenant()).isNull();
    }

    @Test
    void emptyWhenMatchesEverything() {
        PolicySet set = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: default-deny
                  version: "1"
                spec:
                  rules:
                    - id: deny-all
                      clause: "internal policy"
                      then:
                        effect: block
                        code: denied
                        reason: No agent calls are permitted in this change freeze.
                """);

        assertThat(set.rules().get(0).when()).isEqualTo(RuleMatch.ANY);
    }

    @Test
    void supportsAbsentConditions() {
        PolicySet set = PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: purpose-guard
                  version: "1"
                spec:
                  rules:
                    - id: needs-purpose
                      clause: "GDPR Art. 5(1)(b)"
                      when:
                        purpose:
                          absent: true
                        claims:
                          identity.adapter:
                            absent: true
                      then:
                        effect: block
                        code: missing_purpose
                        reason: Purpose code is required.
                """);

        RuleMatch when = set.rules().get(0).when();
        assertThat(when.purpose().absent()).isTrue();
        assertThat(when.claims().get("identity.adapter").absent()).isTrue();
    }

    @Test
    void rejectsUnknownKeys() {
        assertThatThrownBy(() -> PolicySets.parse(VALID.replace(
                "apiVersion: regulus.esploro.io/v1", "apiVersion: regulus.esploro.io/v1\nowner: me")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown key 'owner'");

        assertThatThrownBy(() -> PolicySets.parse(VALID.replace(
                "description: Only UK tenants", "descripton: Only UK tenants")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown key 'descripton'");

        assertThatThrownBy(() -> PolicySets.parse(VALID.replace(
                "tenant: [acme-uk, acme-holding]", "tenants: acme-uk")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown key 'tenants'");

        assertThatThrownBy(() -> PolicySets.parse(VALID.replace(
                "effect: block", "effect: block\n        extra: x")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown key 'extra'");
    }

    @Test
    void rejectsDuplicateYamlKeys() {
        assertThatThrownBy(() -> PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: dup
                  id: dup2
                  version: "1"
                spec:
                  rules: []
                """))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("duplicate");
    }

    @Test
    void rejectsUnsupportedDocumentEnvelope() {
        assertThatThrownBy(() -> PolicySets.parse(VALID.replace("regulus.esploro.io/v1", "regulus.esploro.io/v2")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unsupported value 'regulus.esploro.io/v2'");

        assertThatThrownBy(() -> PolicySets.parse(VALID.replace("kind: PolicySet", "kind: Policy")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unsupported value 'Policy'");

        assertThatThrownBy(() -> PolicySets.parse("apiVersion: regulus.esploro.io/v1\nkind: PolicySet\n"))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("metadata: is required");
    }

    @Test
    void rejectsMissingOrEmptyArgs() {
        String noVersion = """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: no-version
                spec:
                  rules:
                    - id: r
                      then:
                        effect: allow
                """;
        assertThatThrownBy(() -> PolicySets.parse(noVersion))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("metadata.version: is required");

        String noRules = """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: no-rules
                  version: "1"
                spec:
                  rules: []
                """;
        assertThatThrownBy(() -> PolicySets.parse(noRules))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("at least one rule");

        String noOutcome = """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: no-outcome
                  version: "1"
                spec:
                  rules:
                    - id: r
                      clause: "c"
                """;
        assertThatThrownBy(() -> PolicySets.parse(noOutcome))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("spec.rules[0] ('r').then: is required");
    }

    @Test
    void rejectsInvalidOutcomes() {
        assertThatThrownBy(() -> PolicySets.parse(rule("""
                effect: deny
                code: x
                reason: y
                """)))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown effect 'deny'");

        assertThatThrownBy(() -> PolicySets.parse(rule("""
                effect: block
                code: x
                """)))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("requires reason");

        assertThatThrownBy(() -> PolicySets.parse(rule("""
                effect: block
                reason: y
                """)))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("requires code");

        assertThatThrownBy(() -> PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: p
                  version: "1"
                spec:
                  rules:
                    - id: r
                      then:
                        effect: block
                        code: x
                        reason: y
                """))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("requires clause");
    }

    @Test
    void rejectsNullAndUnknownConditionShapes() {
        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("purpose:\n  absent: false")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("absent: must be true");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("purpose:\n  equals: x")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown key 'equals'");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("purpose: []")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("must not be empty");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("tenant: \"\"")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("must not be blank");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("purpose:")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("condition must be a value");
    }

    @Test
    void rejectsInvalidIdentifiersAndDuplicateRules() {
        assertThatThrownBy(() -> PolicySets.parse(rule("effect: allow").replace("- id: r", "- id: Bad_ID")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("must match");

        String duplicate = rule("effect: allow")
                + "    - id: r\n      then:\n        effect: allow\n";
        assertThatThrownBy(() -> PolicySets.parse(duplicate))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("duplicate rule id 'r'");
    }

    @Test
    void rejectsUnresolvedOrMisplacedPlaceholders() {
        assertThatThrownBy(() -> PolicySets.parse(rule("""
                effect: block
                code: x
                reason: "Blocked because ${environment} is set"
                """)))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("may only use ${clause} and ${profile}");

        assertThatThrownBy(() -> PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: p
                  version: "1"
                spec:
                  rules:
                    - id: r
                      clause: "${binding}"
                      then:
                        effect: block
                        code: x
                        reason: y
                """))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("only allowed on a rule with a mechanism");

        assertThatThrownBy(() -> PolicySets.parse("""
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: p
                  version: "1"
                spec:
                  rules:
                    - id: r
                      clause: "c"
                      then:
                        effect: block
                        code: x
                        reason: "value ${nope}"
                """))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("may only use ${clause} and ${profile}");
    }

    @Test
    void readsAllYamlFilesUnderADirectoryInPathOrder(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("10-first.yaml"), doc("first"));
        Files.createDirectories(dir.resolve("nested"));
        Files.writeString(dir.resolve("nested").resolve("20-second.yml"), doc("second"));
        Files.writeString(dir.resolve("notes.txt"), "not a policy");

        List<PolicySet> sets = PolicySets.parseAll(dir);

        assertThat(sets).extracting(PolicySet::id).containsExactly("first", "second");
        assertThat(PolicySets.parseAll(dir.resolve("10-first.yaml")))
                .extracting(PolicySet::id).containsExactly("first");
    }

    @Test
    void parseAllFailsOnMissingOrEmptyDirectory(@TempDir Path dir) {
        assertThatThrownBy(() -> PolicySets.parseAll(dir.resolve("absent")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("does not exist");
        assertThatThrownBy(() -> PolicySets.parseAll(dir))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("no policy files");
    }

    @Test
    void parseAllNamesBothFilesOnDuplicateRuleId(@TempDir Path dir) throws Exception {
        Path first = dir.resolve("a.yaml");
        Path second = dir.resolve("b.yaml");
        Files.writeString(first, doc("a").replace("rule-a", "block-crypto"));
        Files.writeString(second, doc("b").replace("rule-b", "block-crypto"));

        assertThatThrownBy(() -> PolicySets.parseAll(dir))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("duplicate rule id 'block-crypto'")
                .hasMessageContaining(second.toString())
                .hasMessageContaining(first.toString());
    }

    @Test
    void parseAllNamesBothFilesOnDuplicateRuleIdInNestedDirectories(@TempDir Path dir) throws Exception {
        Path first = dir.resolve("base.yaml");
        Path nestedDir = Files.createDirectories(dir.resolve("nested"));
        Path second = nestedDir.resolve("override.yml");
        Files.writeString(first, doc("base").replace("rule-base", "shared-rule"));
        Files.writeString(second, doc("override").replace("rule-override", "shared-rule"));

        assertThatThrownBy(() -> PolicySets.parseAll(dir))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("duplicate rule id 'shared-rule'")
                .hasMessageContaining("in " + second + " (first defined in " + first + ")");
    }

    @Test
    void parseFileNamesTheFileOnFailure(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.yaml");
        Files.writeString(bad, "not: [valid");

        assertThatThrownBy(() -> PolicySets.parse(bad))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("bad.yaml");
        assertThatThrownBy(() -> PolicySets.parseResource("/missing.yaml"))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("classpath resource not found");
    }

    @Test
    void mergeKeepsRuleOrderAndRejectsDuplicateRuleIds() {
        PolicySet a = PolicySets.parse(doc("a"));
        PolicySet b = PolicySets.parse(doc("b"));

        PolicySet merged = PolicySets.merge(List.of(a, b));

        assertThat(merged.id()).isEqualTo("a+b");
        assertThat(merged.version()).isEqualTo("1+1");
        assertThat(merged.rules()).extracting(PolicyRule::id).containsExactly("rule-a", "rule-b");

        PolicySet clash = PolicySets.parse(doc("c").replace("rule-c", "rule-a"));
        assertThatThrownBy(() -> PolicySets.merge(List.of(a, clash)))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("duplicate rule id 'rule-a'");
        assertThat(PolicySets.merge(List.of(a))).isSameAs(a);
        assertThatThrownBy(() -> PolicySets.merge(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesToolArgumentConditionsIncludingNumericOperators() {
        PolicySet set = PolicySets.parse(ruleWithWhen("""
                target:
                  kind: tool
                  id: payment
                args:
                  amount: { gt: 10000 }
                  currency: EUR
                  memo: { absent: true }
                  order:
                    total: { gte: 10.50, lt: 100 }
                """));
        var args = set.rules().get(0).when().args();
        assertThat(args).containsOnlyKeys("amount", "currency", "memo", "order.total");

        NumericCondition amount = (NumericCondition) args.get("amount");
        assertThat(amount.matches(Set.of("10000.01"))).isTrue();
        assertThat(amount.matches(Set.of("10000"))).isFalse();

        ValueCondition currency = (ValueCondition) args.get("currency");
        assertThat(currency.matches(Set.of("EUR"))).isTrue();
        assertThat(currency.matches(Set.of("USD"))).isFalse();

        ValueCondition memo = (ValueCondition) args.get("memo");
        assertThat(memo.matches(Set.of())).isTrue();

        NumericCondition total = (NumericCondition) args.get("order.total");
        assertThat(total.matches(Set.of("10.5"))).isTrue();
        assertThat(total.matches(Set.of("100"))).isFalse();
    }

    @Test
    void parsesBetweenWithInclusiveBounds() {
        PolicySet set = PolicySets.parse(ruleWithWhen("args:\n  score: { between: [0.0, 1.0] }"));
        NumericCondition score = (NumericCondition) set.rules().get(0).when().args().get("score");
        assertThat(score.matches(Set.of("0.0"))).isTrue();
        assertThat(score.matches(Set.of("1.0"))).isTrue();
        assertThat(score.matches(Set.of("1.01"))).isFalse();
    }

    @Test
    void rejectsInvalidToolArgumentConditions() {
        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: { gt: 10, note: hi }")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("when.args.amount")
                .hasMessageContaining("cannot mix numeric operators");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: { gt: \"ten\" }")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("when.args.amount.gt")
                .hasMessageContaining("expected a number");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: { gt: true }")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("expected a number");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: { between: [10] }")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("two numbers");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: { between: [100, 10] }")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("lower <= upper");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: {}")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("numeric operator");

        assertThatThrownBy(() -> PolicySets.parse(ruleWithWhen("args:\n  amount: { absent: true, gt: 1 }")))
                .isInstanceOf(PolicyParseException.class)
                .hasMessageContaining("unknown key 'gt'");
    }

    private static String doc(String id) {
        return """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: %s
                  version: "1"
                spec:
                  rules:
                    - id: rule-%s
                      then:
                        effect: allow
                """.formatted(id, id);
    }

    private static String rule(String thenBlock) {
        return """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: p
                  version: "1"
                spec:
                  rules:
                    - id: r
                      clause: "c"
                      then:
                """ + thenBlock.indent(8).stripTrailing() + "\n";
    }

    private static String ruleWithWhen(String whenBlock) {
        return """
                apiVersion: regulus.esploro.io/v1
                kind: PolicySet
                metadata:
                  id: p
                  version: "1"
                spec:
                  rules:
                    - id: r
                      clause: "c"
                      when:
                """ + whenBlock.indent(8).stripTrailing() + """

                      then:
                        effect: block
                        code: x
                        reason: y
                """;
    }
}
