/**
 * The Regulus policy language: a small, strict YAML format for policy rules, a pure
 * evaluator, and the shipped rules for Regulus' built-in mechanisms.
 *
 * <p>This module has no Spring and no ADK dependency, so rules can be evaluated offline by
 * the Gradle plugin, the CLI and tests. The ADK integration lives in
 * {@code regulus-ai-adk-plugins} behind {@code PolicyDecider}; the format is described in
 * {@code documentation/docs/advanced/policy-language.md} and
 * {@code docs/decisions/ADR-014-policy-language.md}.
 */
package group.esploro.regulus.policy.language;
