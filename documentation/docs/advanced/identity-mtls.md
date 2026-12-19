# Identity adapter: mTLS client certificates

`MtlsIdentityAdapter` maps a verified TLS client certificate to a canonical
Regulus `Identity`. It is meant for service callers — batch jobs, workflow
engines, other agents over A2A — that authenticate with a client certificate
inside a service mesh or at a TLS-terminating gateway.

The adapter lives in `regulus-ai-identity` and has no Spring dependency. The
Spring Boot wiring and servlet filter ship in
`regulus-ai-identity-service-spring-boot-starter`.

## How the certificate is trusted

The adapter only reads the chain the servlet container verified for the
connection and exposed as the `jakarta.servlet.request.X509Certificate`
request attribute. It never reads a certificate forwarded in a header: a
header can be set by any client that reaches the application directly.

In a service-mesh deployment where a sidecar terminates mTLS, configure the
ingress/sidecar to forward the **verified** client certificate (for example
Envoy's `X-Forwarded-Client-Cert` plus a mesh-specific adapter that converts
it to the request attribute), or terminate TLS at the application. Regulus
does not ship a header-trusting adapter because the list of trusted proxies
is deployment-specific.

Before mapping, the adapter rejects a certificate that is expired or not yet
valid (`CertificateExpiredException` / `CertificateNotYetValidException`).

## Mapping rules

Each rule selects a certificate field, a regular expression and the tenant,
jurisdiction and roles to record on the minted `Identity`:

| Property | Required | Meaning |
|---|---|---|
| `field` | yes | `SUBJECT_CN`, `SUBJECT_DN`, `SAN_URI`, `SAN_DNS` or `SAN_EMAIL` |
| `pattern` | yes | Regex matched against the field value; must contain a named group `principal` and may contain `tenant` |
| `tenant-id` | when `pattern` has no `tenant` group | Tenant recorded on the identity |
| `jurisdiction` | yes | `EU`, `UK` or `EU_UK` |
| `roles` | no | Roles granted to the service principal |
| `principal-type` | no | Defaults to `SERVICE` |

Rules are tried in order and the first match wins. A matching rule that
produces no principal or no tenant is a rejection, not a fall-through. The
minted identity has `Principal.PrincipalType.SERVICE` by default and carries
the certificate subject, issuer, serial, matched field and matched value as
claim extensions (`mtls.subject`, `mtls.issuer`, `mtls.serial`,
`mtls.matched_field`, `mtls.matched_value`). Provenance records adapter id
`mtls`, the certificate's `notAfter` as token expiry and the issuer DN as
token issuer.

## Spring Boot configuration

Add `regulus-ai-identity-service-spring-boot-starter` and enable the adapter:

```yaml
regulus:
  identity:
    mtls:
      enabled: true
      rules:
        - field: SAN_URI
          pattern: 'spiffe://acme-bank\.internal/ns/(?<tenant>[^/]+)/sa/(?<principal>[^/]+)'
          jurisdiction: EU_UK
          roles:
            - regulus.killswitch.requester
        - field: SUBJECT_CN
          pattern: 'svc-(?<principal>[a-z0-9-]+)'
          tenant-id: acme-bank
          jurisdiction: UK
```

The autoconfiguration is opt-in (`enabled` defaults to `false`). When
enabled it registers:

- an `MtlsIdentityAdapter` bean (order `50`, the strongest built-in adapter);
- an `MtlsSecurityContextFilter` bean, which calls the adapter for requests
  carrying a client certificate, binds the identity to `IdentityHolder` for
  the request thread and clears it in a `finally` block. Rejections return
  `401` with `{"error":"identity_rejected"}` before any policy code runs.
  Requests without a client certificate, or requests where an identity is
  already bound, pass through untouched.

Invalid configuration fails fast at start-up: an unknown `field` name, a
missing `pattern` or a missing `jurisdiction` stops the application with a
message naming the offending property.

## Ordering and audit

The built-in adapter orders are mTLS `50`, workload identity `75` and OIDC
`100`. When several `IdentityAdapter` beans are registered, the filter
delegates to `OrderedIdentityAdapters`: adapters are sorted by `order()`
(stable on ties) and only adapters whose `recognizes(RequestContext)` is true
participate. The first recognizing adapter authenticates the request and a
rejection from it is final — a malformed stronger credential is never
rescued by a weaker adapter.

The winning adapter's id stays on `Identity.Provenance.adapterId()` and lands
in audit records: `regulus.identity.adapter` in the policy context built by
`PolicyContextBridge`, and `identity_adapter` / `principal_type` in the
`metadata` map of events recorded by `AuditTrail`.

## Programmatic use

```java
MtlsIdentityAdapter adapter = new MtlsIdentityAdapter(List.of(
    MtlsIdentityAdapter.Rule.of(
        MtlsIdentityAdapter.CertificateField.SAN_URI,
        "spiffe://acme-bank\\.internal/ns/(?<tenant>[^/]+)/sa/(?<principal>[^/]+)",
        null,
        Jurisdiction.EU_UK,
        "regulus.killswitch.requester")));

Identity identity = adapter.authenticate(new RequestContext(
    "https", Map.of(), Optional.of(new X509Certificate[]{clientCertificate}), Map.of()));
```

## Service principals and dual control

The minted principal type is `SERVICE`. `RoleBasedKillSwitchAuthorizer`
refuses `SERVICE` and `AGENT` principals for approval and emergency bypass
even when they carry the approver role, unless it is constructed with
`allowServiceApprovers = true`. Such automation can still request a
kill-switch activation for a human to approve. See
[Security architecture](security-architecture.md#kill-switch-authorization).

## Related

- [Identity adapter: workload identity tokens](identity-workload.md)
- [Security architecture](security-architecture.md)
- [Dual control / 4-eyes](../concepts/dual-control.md)
