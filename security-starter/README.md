# Security starter

- [What you get](#what-you-get)
- [Usage](#usage)
- [Extending the chain](#extending-the-chain)
- [Configuration reference](#configuration-reference)
- [Current user](#current-user)

Spring Security auto-configuration shared across services. It owns a single
`SecurityFilterChain` with sensible defaults (CSRF disabled, stateless sessions,
Swagger / GraphQL / internal endpoints and the actuator health and Prometheus
endpoints public, everything else authenticated) and offers pluggable
authentication mechanisms.

## What you get

- **Base filter chain** (`BaseSecurityAutoConfiguration`) — CSRF off, `STATELESS`
  sessions, `permitAll` for `/swagger-ui/**`, `/v3/api-docs/**`,
  `/swagger-ui.html`, `/actuator/health/**`, `/actuator/prometheus`,
  `/graphql`, `/internal/**`, and `authenticated` for any other request,
  including every other actuator endpoint. `@EnableMethodSecurity` is on.
  Extra public paths can be added via `dema.security.permit-all` (see below).
- **JWT authentication** (`JwtAutoConfiguration`) — activates automatically when a
  `JwtDecoder` is present (i.e. when the application configures
  `spring.security.oauth2.resourceserver.jwt.*`). Extracts authorities from a
  configurable claim and renders auth failures as JSON.
- **Current user** (`CurrentUser`) — resolves the caller's id from the JWT
  `sub` claim. `idOrNull()` for code that tolerates an anonymous request,
  `id()` for code that does not. See below.
- **X-Roles header auth** (`XRolesAutoConfiguration`) — opt-in, never in
  `prod` / `production`; contributes an `HttpSecurityCustomizer` that inserts
  the header filter into the chain before authorization.

## Usage

Add the dependency:
```kotlin
implementation("org.demalab:security-starter:7.1.0")
```
The base chain works out of the box. The X-Roles filter is off until you opt in
(see below).

### Extra public paths

Service-specific endpoints that must stay public are declared as ant patterns;
they are applied before the catch-all `authenticated` rule:
```yaml
dema:
  security:
    permit-all:
      - /api/v1/provider/**
      - /dev/sign/**
```

### Actuator endpoints

Only the health probes (`/actuator/health`, `/actuator/health/**`) and the
Prometheus scrape (`/actuator/prometheus`) are public. Every other actuator
endpoint requires authentication: `env`, `configprops`, `threaddump` and
`heapdump` reveal configuration and secrets, and `loggers` accepts writes.
`service-core` exposes only `health` and `prometheus` over HTTP in the first
place; see its README for how to expose more.

An endpoint a service exposes on purpose stays behind authentication unless it
is also listed as a public path:
```yaml
dema:
  security:
    permit-all:
      - /actuator/info
```
> **Behavior change.** Earlier versions permitted `/actuator/**` anonymously.
> A scraper or probe that calls any other actuator path is now rejected as
> unauthenticated and must either send credentials or have the path listed
> above.

### Enabling JWT authentication

JWT auth turns on as soon as the standard resource-server decoder is configured —
there is no custom flag. Point the resource server at your issuer:
```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: https://keycloak/realms/<realm>   # or jwk-set-uri / public-key-location
```
When a `JwtDecoder` bean exists, the starter wires `oauth2ResourceServer` with:

- a converter that reads roles from the configured claim, trims them, and
  upper-cases them into authorities;
- a JSON authentication entry point (see below).

#### Roles claim

Roles are read from a single claim, flattened recursively (any string leaf under
the claim becomes an authority). Default claim is `realm_access`, which resolves
Keycloak's `realm_access -> { roles: [...] }` shape:
```yaml
dema:
  security:
    jwt:
      roles-claim: realm_access   # default
```

#### Authentication entry point

Authentication failures (invalid / expired bearer token) are rendered as JSON
instead of an empty `401`:

- requests whose URI ends with `/graphql` → HTTP `200` with a GraphQL-shaped error
  body `{"errors":[{"message":"Unauthorized","extensions":{"code":"UNAUTHENTICATED"}}]}`,
  so a federation gateway can parse the body instead of choking on an empty 401;
- any other request → HTTP `401` with `{"message":"Unauthorized"}`.

Both responses use `application/json`.

### X-Roles header (local development)

The header mechanism trusts whatever roles the client sends, so it is opt-in.
It turns on when either holds:

- the `local` or `integration-test` profile is active;
- `dema.security.x-roles.enabled=true`.

Any other profile, including no profile at all, leaves it off. The `prod` and
`production` profiles veto it even when the property is set.

> **Behavior change.** Earlier versions enabled the header in every profile
> except `prod` / `production`, including when no profile was active. A
> service or test suite that relies on the header under another profile
> (`dev`, `test`, a custom one) must now opt in with the property, e.g. in
> `application-test.yml`:
> ```yaml
> dema:
>   security:
>     x-roles:
>       enabled: true
> ```

Once enabled, send roles via a header instead of a token:
```
X-Roles: gip,ors
```
Roles are trimmed and upper-cased into authorities (`GIP`, `ORS`) — the same
normalization the JWT converter applies. No `ROLE_` prefix is added, so match
them with `hasAuthority('GIP')` / `hasAnyAuthority(...)`, not `hasRole`.

The filter sits inside the shared `SecurityFilterChain` right before
authorization. Header authorities satisfy URL rules and `@PreAuthorize`
alike. Works with no bearer token; with an existing authentication (a JWT,
or the anonymous token) the filter replaces the authorities while keeping
the principal.

## Extending the chain

Each authentication mechanism contributes one `HttpSecurityCustomizer` bean:
```kotlin
fun interface HttpSecurityCustomizer {
    fun customize(http: HttpSecurity)
}
```
`BaseSecurityAutoConfiguration` injects all `HttpSecurityCustomizer` beans and
applies them to the shared `HttpSecurity` after the base rules and before the
chain is built, so an implementation may use either the raw Java API or the
Kotlin `http { }` DSL. Provide your own bean to add a custom authentication
mechanism; the built-in `JwtAuthCustomizer` is one such implementation.

To override a built-in piece, declare your own bean — the converter, the entry
point, and the JWT customizer are all `@ConditionalOnMissingBean`.

## Configuration reference

| Property                        | Default        | Description                                          |
|---------------------------------|----------------|------------------------------------------------------|
| `dema.security.permit-all`      | `[]`           | Extra ant patterns served without authentication.    |
| `dema.security.jwt.roles-claim` | `realm_access` | JWT claim holding user roles (flattened).            |
| `dema.security.x-roles.enabled` | `false`        | Enables X-Roles header auth outside dev profiles.    |

## Current user

`CurrentUser` is registered by `BaseSecurityAutoConfiguration` and reads the
principal out of the security context:

```kotlin
@Service
class CommentService(private val currentUser: CurrentUser) {

    fun add(text: String): Comment = repo.save(text, author = currentUser.id())
}
```

The `sub` claim is read as a UUID. A request authenticated by something other
than a JWT, or carrying a subject that is not a UUID, counts as no caller at
all: `idOrNull()` returns `null` and `id()` throws
`AuthenticationCredentialsNotFoundException`, which the entry point renders as
401. Absent credentials are an authentication failure, not an authorization one,
so it is deliberately not `AccessDeniedException` and deliberately not 403.

When the subject is present but unparseable, the exception message names it, so
a misconfigured client or a service account issued a non-UUID subject can be told
apart from an unauthenticated call.

Override the bean to change any of this — it is `@ConditionalOnMissingBean`.
