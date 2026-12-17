package group.esploro.regulus.adk.plugins;

import group.esploro.regulus.compliance.ComplianceProfile;
import group.esploro.regulus.compliance.ControlBinding;
import group.esploro.regulus.policy.model.PolicyContext;

final class DefaultPolicyEngine {

    private DefaultPolicyEngine() {}

    static PolicyDecision evaluate(ComplianceProfile profile, PolicyContext context) {
        for (ControlBinding binding : profile.controls()) {
            switch (binding.mechanism()) {
                case "purpose-binding" -> {
                    if (context.getPurposeCode().filter(code -> !code.isBlank()).isEmpty()) {
                        return new PolicyDecision.Block(
                                "missing_purpose",
                                "Purpose code is required under " + profile.displayName(),
                                binding.clause());
                    }
                }
                case "automated-decisions-safeguards" -> {
                    if ("model".equals(attribute(context, PolicyDecider.TARGET_KIND))
                            && "true".equals(attribute(context, "automated_legal_effect"))) {
                        return new PolicyDecision.RequireConfirmation(
                                "art_22_safeguard",
                                "Automated decision with legal effect requires human intervention (" + binding.clause() + ")");
                    }
                }
                case "vulnerable-customer-handling" -> {
                    if ("true".equals(attribute(context, "vulnerable_customer"))) {
                        return new PolicyDecision.RequireConfirmation(
                                "vulnerable_customer",
                                "Enhanced HITL required for vulnerable customer interactions (" + binding.clause() + ")");
                    }
                }
                default -> { /* binding is informational or enforced elsewhere */ }
            }
        }
        return PolicyDecision.ALLOW;
    }

    private static String attribute(PolicyContext context, String key) {
        Object value = context.getAttributes().get(key);
        return value == null ? null : value.toString();
    }
}
