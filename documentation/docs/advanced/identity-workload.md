# Identity adapter: workload identity tokens

`WorkloadIdentityAdapter` authenticates a service caller that presents a
Google-signed ID token as `Authorization: Bearer <token>` and maps the
service-account email to a canonical Regulus `Identity`.

It lives in `regulus-ai-identity-service-spring-boot-starter` next to the
mTLS adapter and follows the same shape as the reference
[OIDC adapter](security-architecture.md#reference-oidc-adapter). It is the
natural identity for ADK agents running on Cloud Run, GKE or Agent Engine
that call another Regulus-controlled service.

## What is verified

The token is a JWT. In order:

1. **Routing.** `recognizes(RequestContext)` peeks at the *unverified* `iss`
   claim only to decide whether the request belongs to this adapter. A
   bearer token whose issuer is in `allowed-issuers` (default
   `https://accounts.google.com` and `accounts.google.com`) goes here; any
   other bearer token passes through to the OIDC path. Routing is not trust.
2. **Signature and time.** The token is decoded by a `JwtDecoder` bound to
   the configured JWKS URI (default Google's published keys at
   `https://www.googleapis.com/oauth2/v3/certs`). The decoder verifies the
   signature and rejects expired / not-yet-valid tokens.
3. **Issuer and audience.** `iss` must be in `allowed-issuers` and `aud` must
   contain the configured `audience` (typically this service's URL). Both are
   checked on the verified claim set.
4. **Service-account email.** The `email` claim must be present; it becomes
   `Principal.id` and `Principal.displayName` with type `SERVICE`. An explicit
   `email_verified: false` is rejected.

Every failure throws `AuthenticationException` and the servlet filter answers
`401` with `{"error":"identity_rejected"}` before any policy code runs. The
minted identity records tenant, jurisdiction and roles from configuration;
claim extensions carry `workload.email`, `workload.issuer`,
`workload.audience` and `workload.subject`. Provenance records adapter id
`workload`, the token's `exp` as token expiry and `iss` as token issuer.

## Spring Boot configuration

```yaml
regulus:
  identity:
    workload:
      enabled: true
      audience: https://agents.acme-bank.internal
      tenant-id: acme-bank
      jurisdiction: UK
      roles:
        - regulus.killswitch.requester
      # Optional overrides (shown with defaults):
      # allowed-issuers:
      #   - https://accounts.google.com
      #   - accounts.google.com
      # jwk-set-uri: https://www.googleapis.com/oauth2/v3/certs
```

The autoconfiguration is opt-in (`enabled` defaults to `false`). When enabled
it registers a `WorkloadIdentityAdapter` bean (order `75`) and a
`WorkloadSecurityContextFilter` bean. `audience`, `tenant-id` and
`jurisdiction` are required; missing values fail start-up.

The verification `JwtDecoder` is created privately by the autoconfiguration
and is not exposed as a bean, so it does not replace or collide with an
application's own Spring Security resource-server decoder.

## Request flow with several adapters

On a servlet request the filters run in this order:

1. `MtlsSecurityContextFilter` (`order 50` of the adapter, filter order
   `HIGHEST_PRECEDENCE + 10`) — handles verified client certificates.
2. `WorkloadSecurityContextFilter` (adapter order `75`, filter order
   `HIGHEST_PRECEDENCE + 20`) — handles Google-issued bearer tokens.
3. `OidcSecurityContextFilter` — handles Spring Security's authenticated
   `JwtAuthenticationToken` for human users; delegates to
   `OrderedIdentityAdapters` when other `IdentityAdapter` beans are present.

Each filter skips a request when an identity is already bound to
`IdentityHolder`. The winning adapter's id is preserved on
`Identity.Provenance.adapterId()`, appears as `regulus.identity.adapter` in
the policy context and as `identity_adapter` / `principal_type` in the
`metadata` of `AuditTrail` events.

## Service principals and dual control

The mapped principal type is `SERVICE`. `RoleBasedKillSwitchAuthorizer`
refuses `SERVICE` and `AGENT` principals for approval and emergency bypass
even when they carry the approver role, unless constructed with
`allowServiceApprovers = true`. A compromised workload token therefore
cannot satisfy dual control on its own, and automation can still request an
activation for a human to approve.

```java
// Default: approvals require a HUMAN principal.
var authorizer = new RoleBasedKillSwitchAuthorizer();

// Explicit opt-in for deployments that approve automation through a service principal.
var authorizerAllowingServices = new RoleBasedKillSwitchAuthorizer(
        RoleBasedKillSwitchAuthorizer.DEFAULT_REQUESTER_ROLE,
        RoleBasedKillSwitchAuthorizer.DEFAULT_APPROVER_ROLE,
        RoleBasedKillSwitchAuthorizer.DEFAULT_EMERGENCY_ROLE,
        true);
```

## Testing without Google

Construct the adapter with a `JwtDecoder` bound to a local public key:

```java
KeyPair keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
JwtDecoder decoder = NimbusJwtDecoder
        .withPublicKey((RSAPublicKey) keyPair.getPublic())
        .build();
WorkloadIdentityAdapter adapter = new WorkloadIdentityAdapter(
        decoder,
        WorkloadIdentityAdapter.DEFAULT_ALLOWED_ISSUERS,
        "https://agents.acme-bank.internal",
        "acme-bank",
        Jurisdiction.UK,
        Set.of("regulus.killswitch.requester"));
```

Sign a JWT with `keyPair.getPrivate()` using the same `iss`, `aud`, `email`,
`email_verified` and `exp` claims. The adapter tests in the starter use this
approach; no network or live Google keys are needed.

## Related

- [Identity adapter: mTLS client certificates](identity-mtls.md)
- [Security architecture](security-architecture.md#reference-oidc-adapter)
- [Dual control / 4-eyes](../concepts/dual-control.md)
