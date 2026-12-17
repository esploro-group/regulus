/**
 * The Regulus compliance controls as Google ADK plugins ({@code com.google.adk.plugins.BasePlugin}).
 * Each overrides the ADK callbacks it needs and calls ADK-free decision logic, which
 * {@link group.esploro.regulus.adk.plugins.RegulusControlPlane} also serves to ADK agents in other
 * languages.
 *
 * <p>The controls:
 * <ul>
 *   <li>{@link group.esploro.regulus.adk.plugins.RegulusAuditPlugin}
 *   <li>{@link group.esploro.regulus.adk.plugins.RegulusKillSwitchPlugin}
 *   <li>{@link group.esploro.regulus.adk.plugins.guard.RegulusIdentityExpiryGuard}
 *   <li>{@link group.esploro.regulus.adk.plugins.RegulusDataResidencyPlugin}
 *   <li>{@link group.esploro.regulus.adk.plugins.RegulusPolicyPlugin}
 *   <li>{@link group.esploro.regulus.adk.plugins.RegulusModelRiskPlugin}
 *   <li>{@link group.esploro.regulus.adk.plugins.RegulusPrivacyPlugin}
 * </ul>
 *
 * <p>Register them, in order, with a {@code Runner}:
 *
 * <pre>{@code
 * RegulusPlugins regulus = RegulusPlugins.builder(ComplianceProfiles.compose(List.of("eu-ai-act", "uk-gdpr")))
 *     .auditSink(AuditSink.jsonl(Path.of("audit.jsonl")))
 *     .residency(RegulusDataResidencyPlugin.allow("europe-west2").withDeploymentRegion("europe-west2"))
 *     .modelRisk(RegulusModelRiskPlugin.tier(Tier.STANDARD))
 *     .build();
 * Runner runner = new InMemoryRunner(rootAgent, "regulus-demo", regulus.asList());
 * }</pre>
 *
 * <p>The order and the reasons for it are on {@link group.esploro.regulus.adk.plugins.RegulusPlugins}.
 * Per-call inputs (purpose code, region, tenant, ...) are read from the session-state keys in
 * {@link group.esploro.regulus.adk.plugins.RegulusState}.
 */
package group.esploro.regulus.adk.plugins;
