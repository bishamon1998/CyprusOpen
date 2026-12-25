# False-positive filter

Adapted from Anthropic's `security-review` command (MIT) for Spring Boot. Apply it to every candidate before it reaches the report.

## Do not report

1. Denial of service, resource exhaustion, missing rate limits, regex DoS. Exceptions: login, password reset, one-time codes and paid calls without a limit (brute force or cost), and a known CVE.
2. Missing hardening without a concrete consequence. "No CSP header" on a JSON-only API is not a finding.
3. Missing validation on a field that reaches nothing sensitive.
4. Test code (`src/test`, fixtures, CI-only passwords), unless a real credential is in it.
5. Log spoofing, missing audit logs.
6. SSRF where only the path or query is controlled. It counts when the host or scheme is, or when a controlled path escapes to another internal service.
7. Theoretical race conditions. Report one only where it is concretely abusable, such as a double withdrawal or a coupon used twice.
8. Documentation files.
9. GitHub Actions issues without a specific trigger by an untrusted person. A `pull_request_target` job that checks out and runs the fork's code is such a trigger.
10. Client-side checks missing in JS/TS: the server is responsible.

## Precedents

- **Environment variables, CLI flags and `application.properties` are trusted.** An attack that needs control over them is not an attack. A URL that comes only from configuration is not SSRF.
- **UUIDs from `UUID.randomUUID()` are unguessable**, but an unguessable id does not replace an ownership check once ids leak through lists, links or logs.
- **React and Angular escape output.** XSS there needs `dangerouslySetInnerHTML`, `bypassSecurityTrustHtml` or a `javascript:` URL.
- **Shell scripts** rarely get untrusted input. Report only with a specific path.
- **Logging** counts when it writes passwords, tokens or personal data, not ids or URLs without secrets.

## Spring-specific

- Bound parameters are safe: `JdbcClient`/`NamedParameterJdbcTemplate` with `:name`, `?` in `JdbcTemplate`, `@Query` with `:name`, derived query methods, Criteria API. String concatenation of a **constant** (table name from a subclass, `static final`) is not injection: trace who passes it.
- `csrf().disable()` is correct for an API authenticated only by a header (`Authorization: Bearer`). It is a hole when a cookie or HTTP Basic authenticates the browser.
- `permitAll()` on login, health, static files and documentation meant to be public is intended.
- No Spring Security at all is fine for a public, read-only API with nothing personal in it. It is a hole once there is a state-changing or private endpoint reachable from outside.
- Exposed `/actuator/health` without details and `/actuator/info` are not findings. A sensitive endpoint on a management port is one only if that port is reachable: check compose, ingress and the proxy.
- `MessageDigest.getInstance("MD5")` for an ETag, cache key or checksum is fine. For passwords, tokens and signatures it is not.
- `new Random()` for jitter, sampling or tests is fine. For tokens, codes and passwords it is not.
- `ObjectMapper` / `JsonMapper` without default typing does not deserialize arbitrary classes. `@JsonTypeInfo(use = Id.NAME)` with listed subtypes is safe.
- `new Yaml()` in SnakeYAML 2.x no longer builds arbitrary classes by default. In 1.x it does.
- `XmlMapper` from Jackson disables external entities. The JDK factories do not, until configured.
- A record or DTO as `@RequestBody` limits which fields can be bound. An entity does not.
- Default passwords in a compose file bound to `127.0.0.1` for local development are LOW at most. The same value as a fallback in production config is a finding.

## Questions for the remaining candidates

1. Can I write the concrete request or steps, using the paths and names in this code?
2. What does the attacker have afterwards that they did not have before?
3. Did I read every line between the input and the dangerous call, or am I assuming one?
4. Would the person who owns this code agree after reading the explanation?

A "no" to 1 or 2 means drop it. A "no" to 3 means go and read. Confidence: 9-10 the full path is confirmed in code, 8 a clear pattern with a known way to exploit it, 6-7 one fact is missing, below 6 speculation.
