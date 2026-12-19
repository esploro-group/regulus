/**
 * mTLS client-certificate {@link group.esploro.regulus.identity.spi.IdentityAdapter}
 * for service callers. The certificate chain is the one the servlet container
 * verified for the connection; mapping from a SAN or subject field to the
 * principal, tenant and jurisdiction is rule based.
 */
package group.esploro.regulus.identity.mtls;
