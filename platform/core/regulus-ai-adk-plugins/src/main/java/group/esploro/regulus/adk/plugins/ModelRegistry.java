package group.esploro.regulus.adk.plugins;

import java.util.Map;

/**
 * Maps model IDs to their assigned risk tier. The default registry ships with
 * conservative tiers for common Gemini / OpenAI / Anthropic models; real
 * deployments override via {@link #of(Map)} or by wiring a persistent store.
 */
public interface ModelRegistry {

    RegulusModelRiskPlugin.Tier tierOf(String modelId);

    /**
     * Whether {@code modelId} is listed, as opposed to falling back to a default tier. The model
     * risk plugin writes an audit event for every call to an unregistered model. Registries
     * written as a lambda report every model as registered.
     */
    default boolean isRegistered(String modelId) {
        return true;
    }

    /** A fixed mapping. Models not in it are unregistered and get {@code EXPERIMENTAL}. */
    static ModelRegistry of(Map<String, RegulusModelRiskPlugin.Tier> mapping) {
        Map<String, RegulusModelRiskPlugin.Tier> copy = Map.copyOf(mapping);
        return new ModelRegistry() {
            @Override
            public RegulusModelRiskPlugin.Tier tierOf(String modelId) {
                return modelId == null ? RegulusModelRiskPlugin.Tier.EXPERIMENTAL
                        : copy.getOrDefault(modelId, RegulusModelRiskPlugin.Tier.EXPERIMENTAL);
            }

            @Override
            public boolean isRegistered(String modelId) {
                return modelId != null && copy.containsKey(modelId);
            }
        };
    }

    static ModelRegistry defaultRegistry() {
        return of(Map.ofEntries(
                Map.entry("gemini-2.5-flash", RegulusModelRiskPlugin.Tier.STANDARD),
                Map.entry("gemini-2.5-pro", RegulusModelRiskPlugin.Tier.REGULATED),
                Map.entry("gemini-2.0-flash", RegulusModelRiskPlugin.Tier.STANDARD),
                Map.entry("gpt-4o", RegulusModelRiskPlugin.Tier.REGULATED),
                Map.entry("gpt-4o-mini", RegulusModelRiskPlugin.Tier.STANDARD),
                Map.entry("claude-opus-4-7", RegulusModelRiskPlugin.Tier.REGULATED),
                Map.entry("claude-sonnet-4-6", RegulusModelRiskPlugin.Tier.STANDARD),
                Map.entry("claude-haiku-4-5", RegulusModelRiskPlugin.Tier.STANDARD)
        ));
    }
}
