/**
 * Spring Boot configuration for service-caller identity adapters: mTLS client
 * certificates ({@code identity.service.mtls}) and Google-signed workload
 * identity tokens ({@code identity.service.workload}). Both adapters are
 * opt-in and register a servlet filter that binds the minted
 * {@code group.esploro.regulus.identity.Identity} to the request thread.
 */
package group.esploro.regulus.identity.service;
