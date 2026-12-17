/**
 * Bridges the canonical {@link group.esploro.regulus.identity.Identity} into
 * {@link group.esploro.regulus.policy.model.PolicyContext}, the input that policy
 * guards and the ADK {@code PolicyDecider} consume. Kept in its own module so
 * {@code regulus-ai-identity} stays a leaf.
 */
package group.esploro.regulus.identity.bridge;
