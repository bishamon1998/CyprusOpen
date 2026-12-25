# What to check in Spring Boot

Contents: 1 Access control · 2 Authentication and sessions · 3 Injection · 4 Deserialization, XML, templates · 5 SSRF, files, redirects · 6 Data binding and exposure · 7 Actuator and dev tools · 8 Configuration and secrets · 9 Crypto · 10 Messaging, WebSocket, GraphQL, AI · 11 Containers and CI · 12 Boot 4 / Security 7

The scanner category that lists candidates is in brackets.

## 1. Access control [security-config, endpoints]

Most serious holes in Spring applications are here, and pattern search does not find them. Build a table: endpoint, who may call it, whose data it touches, where that is enforced.

- **Object-level access (IDOR).** `findById(id)` with an id from the request and no owner check. Safe: `findByIdAndOwnerId(id, currentUser.id())`, or `@PostAuthorize`/`@PreAuthorize` that really compares the owner. Check update and delete as well as read.
- **Function-level access.** Admin or internal endpoints that only `authenticated()` protects. A role check in the UI alone.
- **Rule order.** The first matching rule wins: a broad `permitAll()` above a narrow `hasRole()` disables it. The chain should end in `anyRequest().denyAll()` or `.authenticated()`.
- **Several `SecurityFilterChain` beans.** Check `@Order` and `securityMatcher`: a request that no chain matches is not protected at all.
- **`web.ignoring()`** turns off every filter for the path. It should hold static files only.
- **HTTP method gaps.** `requestMatchers(HttpMethod.POST, "/x")` leaves `PUT`, `PATCH` and `DELETE` on the same path to later rules.
- **Method security that does not run.** `@PreAuthorize` without `@EnableMethodSecurity`, on a `private` or `final` method, or called from the same class (the proxy is bypassed). `@Secured` and `@RolesAllowed` need `securedEnabled` / `jsr250Enabled`.
- **`hasRole("ROLE_X")` vs `hasAuthority("X")`** mismatches, and scopes from a JWT (`SCOPE_x`) compared with roles.
- **Spring Data REST** (`@RepositoryRestResource`, starter `data-rest`) publishes every repository with write access by default.
- **Identity from the request.** A `userId`, role or tenant from the body, a query parameter or a header such as `X-User-Id` that is trusted without a gateway which strips it.

## 2. Authentication and sessions [security-config, crypto]

- **Passwords**: `BCrypt`, `Argon2`, `scrypt` or `PBKDF2` through a `PasswordEncoder`. Holes: `NoOpPasswordEncoder`, `{noop}`, MD5/SHA, own schemes.
- **JWT**: the signature must be verified before any claim is read. Check for decode-only calls (`JWT.decode`, reading the payload with Base64), an algorithm taken from the token header, a short or hardcoded HMAC key, missing expiry. A resource server with only `issuer-uri` or `jwk-set-uri` accepts tokens issued for other clients: check `spring.security.oauth2.resourceserver.jwt.audiences`.
- **Custom filters**: an exception or missing token must not fall through with someone else's or a default identity. A filter that is also a `@Component` gets registered in the servlet chain twice, once outside Spring Security.
- **CSRF** disabled while a session cookie, remember-me or HTTP Basic authenticates browsers.
- **CORS**: `allowedOriginPatterns("*")` or a reflected origin together with `allowCredentials(true)`. A regex or `endsWith` origin check that `evil-example.com` passes.
- **Session**: `sessionFixation().none()`, cookies without `secure` and `http-only`, tokens in URLs.
- **Login, reset, one-time codes**: no limit on attempts, different answers for existing and missing accounts, reset tokens that are predictable, reusable or do not expire, reset links built from the `Host` header.
- **OAuth2 client**: account linking by e-mail address without checking `email_verified`.

## 3. Injection [sql, command, expression]

- **SQL/JPQL/HQL**: request data concatenated or `.formatted()` into a query, including native `@Query` with SpEL, `EntityManager.createQuery`, `JdbcTemplate`, `JdbcClient.sql`. Parameters cannot bind table names, columns and `ORDER BY`, so those need an allowlist. `JpaSort.unsafe` with user input is injection. MyBatis: `${}` is raw, `#{}` is bound.
- **LIKE** with user input: `%` and `_` are not escaped. A finding only if it widens access to data.
- **SpEL**: `parseExpression` with user data, a value placed inside `@PreAuthorize`, `@Cacheable` or `@Value` text, `StandardEvaluationContext`. `SimpleEvaluationContext` limits it but is no excuse for evaluating input. Input reaching SpEL usually means code execution.
- **Bean Validation**: user input inside `buildConstraintViolationWithTemplate(...)` is evaluated as EL.
- **Commands**: `Runtime.exec(String)`, `ProcessBuilder("sh", "-c", input)`. An argument list without a shell is safer, but the program's own options can still be injected (`--output=...`).
- **LDAP, XPath, NoSQL** (`BasicQuery`, `$where`), **JNDI** `lookup(input)`, `ScriptEngine`, Groovy.
- **Header and log targets**: user data in mail headers (`setSubject`, `addRecipient`).

## 4. Deserialization, XML, templates [deserialization, xml, templates]

- `ObjectInputStream`, `SerializationUtils.deserialize`, `XMLDecoder`, XStream without an allowlist, Hessian or Kryo without class registration: code execution on untrusted bytes. Redis and session stores with JDK serialization count if someone else can write to them.
- Jackson: `activateDefaultTyping` / `enableDefaultTyping` with a broad validator, `@JsonTypeInfo(use = Id.CLASS)` or `MINIMAL_CLASS` on types that come from requests.
- **XXE**: `DocumentBuilderFactory`, `SAXParserFactory`, `XMLInputFactory`, `TransformerFactory`, `SchemaFactory`, dom4j, JDOM. Safe: `disallow-doctype-decl` set to true, or for StAX `SUPPORT_DTD` false. `FEATURE_SECURE_PROCESSING` alone is not enough. Office files, SVG, KML and SOAP are XML too.
- **Template injection**: user text used as the template itself (FreeMarker `new Template`, Velocity `evaluate`, Thymeleaf `process(String)`), and view names from input (`return "page/" + name`), which Thymeleaf evaluates in fragments.
- **HTML output**: `th:utext`, `[(...)]`, `?no_esc`, or a controller that returns user data as `text/html`.

## 5. SSRF, files, redirects [http-client, files, redirects]

- **SSRF**: host or scheme from the request, a webhook, or a feed. Weak checks: `startsWith("https://good.com")` without a trailing `/` (passes `https://good.com.evil.com` and `https://good.com@evil.com`), checking the string but not the resolved address, following redirects after the check. Targets: `169.254.169.254`, internal services, the management port.
- **Path traversal**: `Path.of(base, input)` or `resolve(input)` without `normalize()` followed by `startsWith(base)`. An absolute input replaces the base entirely. Also `getOriginalFilename()`, `ResourceLoader.getResource(input)` (accepts `file:` and `http:`).
- **Zip Slip**: `entry.getName()` written to disk without the same check.
- **Uploads**: type decided by the client's `Content-Type` or file extension, files served from the same origin as HTML or SVG, stored in a directory the server executes or serves.
- **Open redirect**: `"redirect:" + input`, `sendRedirect(input)`. MEDIUM only in a login or OAuth flow, otherwise usually noise.

## 6. Data binding and exposure [binding, logging]

- **Mass assignment**: a JPA entity as `@RequestBody` or `@ModelAttribute`, so the client can set `role`, `owner`, `balance` or `id`. Fix: a request record with only the allowed fields.
- `setDisallowedFields` as the only protection is fragile (several CVEs): use a DTO or an allowlist.
- **Responses** that return entities: password hashes, tokens, internal notes, other people's data in nested objects.
- **Errors**: exception messages, SQL or stack traces in responses, including `@ExceptionHandler` that returns `ex.getMessage()`.
- **Logs**: request bodies, `Authorization` headers, tokens, personal data.
- **Caching**: private responses with `Cache-Control: public`, or `@Cacheable` whose key leaves out the user or tenant.

## 7. Actuator and dev tools [config, components]

Exposure and access are two separate gates and both must be open.

- Over HTTP only `health` is exposed by default. Look for `management.endpoints.web.exposure.include=*` or a list with any of these, also as an environment variable (`MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE`):
  - `heapdump`: all memory, including passwords and tokens. `env`, `configprops`: configuration, readable with `show-values=always`.
  - `loggers`, `shutdown`, `gateway`, `jolokia`, `refresh`, `restart`: change the running application. A writable `env` plus `refresh` (Spring Cloud) leads to code execution.
  - `httpexchanges`, `threaddump`, `logfile`, `mappings`, `beans`, `sessions`: leak data or structure.
- `heapdump` and `shutdown` have access `none` by default, so they also need `management.endpoint.<id>.access`. Before Boot 3.5 this did not cover `heapdump`: exposing it was enough.
- An own `SecurityFilterChain` replaces Boot's default one: check that it covers `/actuator/**`.
- A separate `management.server.port` protects nothing by itself: check that it is not published.
- **H2 console** enabled outside development, above all with `web-allow-others=true`: code execution through the JDBC URL.
- **DevTools** with `spring.devtools.remote.secret` set or packed into the production jar.
- **Swagger UI / springdoc, GraphiQL**: only worth reporting if they reveal internal or admin endpoints.

## 8. Configuration and secrets [config, secrets]

- Credentials committed in properties, YAML, Java, compose files, Dockerfiles or CI. `${DB_PASSWORD:changeme}` is a working default password: required values should have no fallback.
- Secrets in git history stay valid after the file is deleted: they need to be revoked, not only removed.
- `spring.web.error.include-message`, `include-stacktrace` or `include-exception` opened up. These are safe by default.
- `logging.level` DEBUG/TRACE for `org.springframework.security`, `org.springframework.web` or SQL parameter binding in the production profile, `spring.mvc.log-request-details=true`.
- `server.forward-headers-strategy` set while the application is reachable without a proxy: clients can forge IP address, host and scheme. Matters when the code uses them for access, limits or links.
- Profiles: which one is active in production, and does a `dev` or `test` profile open security?
- The database role the application uses: superuser, or shared between modules.

## 9. Crypto [crypto]

- `SecureRandom` for tokens, codes and passwords, never `Random`, `Math.random`, `ThreadLocalRandom` or `RandomStringUtils.insecure()`.
- `Cipher.getInstance("AES")` means ECB. Use `AES/GCM/NoPadding` with a new nonce per message.
- Trust-all `X509TrustManager`, `NoopHostnameVerifier`, `TrustSelfSignedStrategy` outside tests.
- Signatures, tokens and API keys compared with `equals` where timing can be measured: `MessageDigest.isEqual`. LOW on its own.
- Webhooks accepted without verifying the sender's signature.

## 10. Messaging, WebSocket, GraphQL, AI [components, endpoints]

- Kafka/Rabbit/JMS listeners: `spring.json.trusted.packages=*`, Java serialization, messages trusted as already authorized.
- WebSocket/STOMP: `setAllowedOrigins("*")`, and missing authorization on `SUBSCRIBE` and `SEND`: securing the HTTP handshake does not cover destinations.
- GraphQL: authorization per resolver, not only on `/graphql`. Batching used for brute force.
- Spring AI: tools or SQL that a prompt can trigger with more rights than the user has, model output used as SQL, HTML or a command.
- gRPC and scheduled or internal endpoints reachable without authentication.

## 11. Containers and CI [config, secrets]

- The container runs as root, the image contains `.env`, keys or `.git`, secrets passed as `ARG` or `ENV` at build time.
- Database, broker or management ports published on all interfaces (`"5432:5432"` instead of `"127.0.0.1:5432:5432"`). Docker bypasses many host firewalls.
- A reverse proxy that forwards more than intended (`/actuator`, `/internal`), or whose path rules differ from Spring's (`/admin/`, `/admin;x`, `%2f`).
- CI: `pull_request_target` running fork code, `${{ github.event.* }}` text placed inside `run:`.

## 12. Boot 4 / Security 7

Old names fail silently or do not compile, so check which generation the project is on before judging code or suggesting a fix. Checked against the published 4.1.2 and Security 7.1.2 jars.

| Topic | Boot 4 / Security 7 |
|---|---|
| `server.error.*` | Replaced by `spring.web.error.*`. Old keys are **ignored**. Harmless where they repeat the defaults (all `never`), but the setting is not doing what its author believes |
| Endpoint on/off | `management.endpoint.<id>.access=none\|read-only\|unrestricted`, `management.endpoints.access.default`, upper limit `management.endpoints.access.max-permitted` |
| Path matchers | `AntPathRequestMatcher` and `MvcRequestMatcher` are gone, `requestMatchers("/x/**")` uses `PathPatternRequestMatcher` |
| `authorizeRequests`, `.and()`, `WebSecurityConfigurerAdapter` | Gone: `authorizeHttpRequests` and lambdas only |
| Method security | `@EnableMethodSecurity`. `@EnableGlobalMethodSecurity` is the old form |
| Starters | `spring-boot-starter-security-oauth2-resource-server` and `-client`. The old `spring-boot-starter-oauth2-*` names are deprecated |
| Jackson 3 | Package `tools.jackson`, class `JsonMapper`. Search for both packages |

Path matching between a security rule and a controller has been a repeated source of bypasses, for example [CVE-2026-59414](https://spring.io/security/cve-2026-59414) (`EndpointRequest` and `PathRequest` with trailing slashes, fixed in Boot 4.1.3 and 4.0.10). For the current list always look at https://spring.io/security, not at this file.
