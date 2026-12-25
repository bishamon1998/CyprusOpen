#!/usr/bin/env python3
"""Lists what a security audit of a Spring Boot project has to read. Standard library only, no network.

Usage: scan.py [root] [--only category,category] [--max N] [--include-tests]

Prints components, HTTP endpoints, risky configuration, possible secrets (masked) and candidate lines by category.
A candidate is a place to read, not a finding.
"""
import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

SKIPPED_FOLDERS = {".git", ".claude", "target", "build", "out", "node_modules", "dist", ".gradle", ".idea", ".mvn", "bin"}
CODE = {".java", ".kt", ".groovy"}
CONFIG = {".properties", ".yml", ".yaml"}
MAX_FILE_BYTES = 2_000_000

COMPONENTS = {
    "Spring Security": r"spring-boot-starter-security|spring-security-(web|config)",
    "OAuth2 / JWT": r"oauth2-(resource-server|client|authorization-server)|jjwt|java-jwt|nimbus-jose",
    "Actuator": r"spring-boot-starter-actuator",
    "DevTools": r"spring-boot-devtools",
    "H2 (console possible)": r"spring-boot-h2console|<artifactId>h2</artifactId>|com\.h2database",
    "Spring Data REST (publishes repositories)": r"data-rest",
    "JPA / Hibernate": r"data-jpa|hibernate-core",
    "MyBatis": r"mybatis",
    "WebFlux": r"starter-webflux",
    "WebSocket": r"starter-websocket",
    "GraphQL": r"starter-graphql",
    "Template engine": r"thymeleaf|freemarker|velocity|mustache",
    "Spring Cloud": r"spring-cloud",
    "Spring AI": r"spring-ai",
    "Messaging": r"spring-kafka|starter-amqp|starter-kafka|starter-activemq|starter-artemis",
    "Redis": r"data-redis",
    "Swagger / springdoc": r"springdoc|springfox",
    "Deserialization-prone library": r"xstream|kryo|hessian|commons-collections</artifactId>|fastjson",
}

SQL_WORD = r"(?i:select\s|insert\s+into|update\s|delete\s+from|merge\s+into|where\s|order\s+by|from\s)"
CANDIDATES = {
    "security-config": [
        r"SecurityFilterChain|securityMatcher|permitAll\(|anyRequest\(|web\.ignoring|WebSecurityCustomizer",
        r"csrf\b.*(disable|ignoring)|frameOptions|sessionFixation|AbstractHttpConfigurer::disable",
        r"@(Pre|Post)(Authorize|Filter)|@Secured|@RolesAllowed|@Enable(Global)?MethodSecurity",
        r"@CrossOrigin|CorsConfiguration|allowedOrigin|allowCredentials|addCorsMappings",
        r"EndpointRequest\.|PathRequest\.|OncePerRequestFilter|GenericFilterBean|implements\s+Filter\b",
        r"getHeader\(|@RequestHeader|X-User|X-Forwarded",
    ],
    "sql": [
        r"\"[^\"]*" + SQL_WORD + r"[^\"]*\"\s*(\+|\.formatted|\.concat)",
        r"\+\s*\"[^\"]*" + SQL_WORD,
        r"String\.format\(\s*\"[^\"]*" + SQL_WORD,
        r"\.(createQuery|createNativeQuery|createSQLQuery|sql|query\w*|update|execute|batchUpdate)\([^\"]*\"[^\"]*\"\s*\+",
        r"\"\"\"\s*\.formatted\(",
        r"JpaSort\.unsafe|createStatement\(\)|@Query\(.*#\{|\$\{[^}]*\}.*(?i:from|where)|BasicQuery\(|\$where",
    ],
    "command": [r"Runtime\.getRuntime\(\)|new\s+ProcessBuilder|\bexec\(|CommandLine\.parse"],
    "expression": [
        r"SpelExpressionParser|parseExpression\(|StandardEvaluationContext|buildConstraintViolationWithTemplate",
        r"ScriptEngine|GroovyShell|GroovyClassLoader|MVEL|Ognl|InitialContext|JndiTemplate|\.lookup\(",
    ],
    "deserialization": [
        r"ObjectInputStream|SerializationUtils|XMLDecoder|XStream|Hessian|new\s+Kryo|JdkSerializationRedisSerializer",
        r"(enable|activate)DefaultTyping|Id\.(CLASS|MINIMAL_CLASS)|new\s+Yaml\(|trusted\.packages|JSON\.parseObject",
    ],
    "xml": [
        r"DocumentBuilderFactory|SAXParserFactory|XMLInputFactory|TransformerFactory|SchemaFactory|XPathFactory",
        r"SAXReader|SAXBuilder|XMLReaderFactory|disallow-doctype-decl|SUPPORT_DTD|ACCESS_EXTERNAL",
    ],
    "templates": [r"th:utext|\[\([^)]*\)\]|\?no_esc|new\s+Template\(|Velocity\.evaluate|templateEngine\.process|TEXT_HTML"],
    "http-client": [
        r"\b(RestTemplate|RestClient|WebClient|HttpClient|OkHttpClient)\b(?!\s+\w+;)|@FeignClient|@HttpExchange",
        r"new\s+URL\(|URI\.create\(|new\s+URI\(|openConnection\(|openStream\(|followRedirects",
    ],
    "files": [
        r"new\s+File\(|Paths\.get\(|Path\.of\(|Files\.\w+\(|\.transferTo\(|getOriginalFilename|MultipartFile",
        r"ZipInputStream|ZipFile|ZipEntry|TarArchive|FileSystemResource|UrlResource|getResource\(",
    ],
    "redirects": [r"\"(redirect|forward):|sendRedirect\(|RedirectView|HttpHeaders\.LOCATION|\.location\((URI|new)"],
    "binding": [
        r"@RequestBody|@ModelAttribute|@InitBinder|set(Dis)?[aA]llowedFields|initDirectFieldAccess",
        r"@RepositoryRestResource|@RestResource|BeanUtils\.copyProperties",
    ],
    "crypto": [
        r"getInstance\(\s*\"(MD5|MD4|SHA-?1|DES|DESede|RC4|AES|Blowfish)\b|/ECB/|new\s+Random\(|Math\.random|ThreadLocalRandom|RandomStringUtils",
        r"X509TrustManager|HostnameVerifier|TrustAll|TrustSelfSigned|NoOpPasswordEncoder|\{noop\}|DefaultPasswordEncoder",
        r"Jwts\.|JWT\.decode|JWTParser|SignedJWT|NimbusJwtDecoder|HmacSHA|SecretKeySpec|Base64\.get\w*Decoder",
    ],
    "logging": [
        r"(?i)\blog(ger)?\.\w+\(.*(passw|token|secret|authorization|cookie|credential|api.?key)",
        r"printStackTrace\(|(ex|e|exception|error)\.getMessage\(\).*(body|ResponseEntity|detail)|(body|detail)\(.*\.getMessage\(\)",
    ],
}
CANDIDATE_PATTERNS = {name: re.compile("|".join(f"(?:{part})" for part in parts if not part.startswith("(?i)"))
                                       ) for name, parts in CANDIDATES.items()}
CASE_INSENSITIVE = {name: [re.compile(part) for part in parts if part.startswith("(?i)")]
                    for name, parts in CANDIDATES.items()}
MAPPER_RAW = re.compile(r"\$\{[^}]+\}")

ENDPOINT = re.compile(r"@(Get|Post|Put|Patch|Delete|Request)Mapping\b(?:\(([^)]*)\)?)?"
                      r"|@(MessageMapping|SubscribeMapping|KafkaListener|RabbitListener|JmsListener|QueryMapping"
                      r"|MutationMapping|SchemaMapping|ServerEndpoint|WebServlet|\w*Endpoint)\b(?:\(([^)]*)\)?)?"
                      r"|RouterFunctions\.|\.(GET|POST|PUT|PATCH|DELETE)\(\"")

SENSITIVE_ENDPOINTS = {"*", "heapdump", "threaddump", "env", "configprops", "loggers", "shutdown", "httpexchanges",
                       "logfile", "beans", "mappings", "sessions", "jolokia", "gateway", "refresh", "restart",
                       "quartz", "scheduledtasks", "caches", "conditions", "auditevents", "startup", "sbom", "flyway",
                       "liquibase"}
SECRET_KEY = re.compile(r"(?i)(passw(or)?d|secret|token|api-?key|private-?key|access-?key|credentials?)$")
SECRET_VALUES = [
    ("private key", re.compile(r"-----BEGIN (?:[A-Z]+ )*PRIVATE KEY-----")),
    ("AWS access key", re.compile(r"\b(?:AKIA|ASIA)[0-9A-Z]{16}\b")),
    ("GitHub token", re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{40,})")),
    ("Slack token", re.compile(r"\bxox[abprs]-[A-Za-z0-9-]{10,}")),
    ("Google API key", re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b")),
    ("API key", re.compile(r"\bsk-(?:[A-Za-z]+-)*[A-Za-z0-9_-]{20,}")),
    ("JWT", re.compile(r"\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]+")),
    ("password in a URL", re.compile(r"\b[a-z][a-z0-9+.-]*://[^\s:/@\"'<>${}]+:([^\s@/\"'<>${}]{3,})@")),
    ("literal assigned to a secret name", re.compile(
        r"(?i)\b\w*(?:passw(?:or)?d|secret|api_?key|access_?token|private_?key)\w*\s*=\s*[\"']([^\"'\s${}<>]{8,})[\"']")),
]
SENSITIVE_FILE = re.compile(r"(^|/)(\.env(\.(?!example|sample|template)[\w.-]+)?|[\w.-]+\.(pem|key|jks|p12|pfx|keystore)|id_(rsa|ed25519|ecdsa)"
                            r"|service-account[\w.-]*\.json|credentials(\.json)?)$")


def files_in(root):
    for folder, folders, names in os.walk(root):
        folders[:] = sorted(name for name in folders if name not in SKIPPED_FOLDERS)
        for name in sorted(names):
            path = Path(folder, name)
            try:
                if not path.is_symlink() and path.stat().st_size <= MAX_FILE_BYTES:
                    yield path
            except OSError:
                continue


def is_test(relative):
    parts = relative.lower().split("/")
    return any(part in {"test", "tests", "testfixtures", "integrationtest", "fixtures"} for part in parts[:-1])


def read(path):
    try:
        return path.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        return ""
    except OSError as failed:
        print(f"! not read: {path}: {failed}", file=sys.stderr)
        return ""


def mask(value):
    return value[:4] + "***" if len(value) > 8 else "***"


def redact(line):
    """Hides secret values in a printed line of code."""
    for _, pattern in SECRET_VALUES:
        line = pattern.sub(lambda found: found[0].replace(found[found.lastindex or 0], mask(found[found.lastindex or 0])), line)
    return line


def properties(path, text):
    """Yields (line number, key, value). YAML support covers nested keys and simple lists, which config files use."""
    if path.suffix == ".properties":
        for number, line in enumerate(text.splitlines(), 1):
            found = re.match(r"\s*([^#!\s=:][^=:\s]*)\s*[=:]\s*(.*)", line)
            if found:
                yield number, found[1], found[2].strip()
        return
    stack = []
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        if line.startswith("---"):
            stack = []
            continue
        indent = len(line) - len(line.lstrip())
        item = re.match(r"\s*-\s+(.*)", line)
        content = item[1] if item else line.strip()
        found = re.match(r"[\"']?([\w./\[\]*-]+)[\"']?\s*:(?:\s+(.*))?$", content)
        while stack and (stack[-1][0] > indent or (stack[-1][0] == indent and not item)):
            stack.pop()
        prefix = ".".join(key for _, key in stack)
        if found:
            value = re.sub(r"\s+#.*$", "", found[2] or "").strip().strip("\"'")
            yield number, f"{prefix}.{found[1]}" if prefix else found[1], value
            stack.append((indent + (2 if item else 0), found[1]))
        elif item:
            env = re.match(r"[\"']?([A-Za-z_][\w.]*)=(.*?)[\"']?$", content)
            yield (number, f"{prefix}.{env[1]}", env[2]) if env else (number, prefix, content.strip("\"'"))


def spring_name(key):
    """Relaxed binding: compose variables such as SPRING_H2_CONSOLE_ENABLED name the same property."""
    last = key.rsplit(".", 1)[-1]
    if re.fullmatch(r"(SPRING|SERVER|MANAGEMENT|LOGGING)_[A-Z0-9_]+", last):
        key = last.replace("_", ".")
    return key.lower().replace("-", "").replace("_", "")


def config_risk(key, value, boot):
    name, low = spring_name(key), value.lower()
    if name.startswith("management.endpoints.web.exposure.include"):
        ids = {part.strip(" \"'[]") for part in low.split(",")} & SENSITIVE_ENDPOINTS
        return f"actuator endpoints exposed over HTTP: {', '.join(sorted(ids))}" if ids else None
    if re.fullmatch(r"management\.endpoint\.(heapdump|shutdown)\.(access|enabled)", name) and low not in {"none", "false"}:
        return "dangerous actuator endpoint switched on"
    if name == "management.endpoints.access.default" and low == "unrestricted":
        return "all actuator endpoints allowed, including heapdump and shutdown"
    if re.fullmatch(r"management\.endpoint\.\w+\.showvalues", name) and low != "never":
        return "actuator shows configuration values"
    if name == "management.endpoint.health.showdetails" and low == "always":
        return "health details visible to everyone"
    if re.match(r"(server|spring\.web)\.error\.include(message|stacktrace|exception|bindingerrors)", name) \
            and low not in {"never", "false"}:
        return "error responses include internal details"
    if name.startswith("server.error.") and boot and boot[0] >= 4:
        return "ignored since Boot 4: the key is now spring.web.error.*"
    if name == "spring.h2.console.enabled" and low == "true":
        return "H2 console enabled"
    if name == "spring.h2.console.settings.weballowothers" and low == "true":
        return "H2 console open to other machines"
    if name == "spring.devtools.remote.secret":
        return "remote DevTools enabled"
    if re.match(r"logging\.level\.(root|org\.springframework(\.(security|web)\S*)?|org\.hibernate\.(type|orm\.jdbc\.bind)\S*)$", name) \
            and low in {"debug", "trace"}:
        return "verbose logging can record credentials or personal data"
    if name == "spring.mvc.logrequestdetails" and low == "true":
        return "request parameters and headers are logged"
    if name == "server.forwardheadersstrategy" and low != "none":
        return "trusts X-Forwarded-* headers: is the application reachable without the proxy?"
    if re.fullmatch(r"server\.servlet\.session\.cookie\.(secure|httponly)", name) and low == "false":
        return "session cookie protection off"
    if name == "server.servlet.session.cookie.samesite" and low == "none":
        return "session cookie sent on cross-site requests"
    if re.match(r"spring\.graphql\.(graphiql\.enabled|cors\.allowedorigin)", name) and low not in {"false", ""}:
        return "GraphQL development tool or CORS"
    if "trusted.packages" in name and "*" in low:
        return "deserializes any class from messages"
    if re.fullmatch(r"spring\.security\.oauth2\.resourceserver\.jwt\.(issueruri|jwkseturi)", name):
        return "resource server: check that jwt.audiences is set too"
    return None


def config_secret(key, value):
    if not SECRET_KEY.search(key.rsplit(".", 1)[-1].replace("_", "-")) or not value:
        return None
    fallback = re.fullmatch(r"\$\{[^}:]+:(-)?([^}?]*)\}", value)
    if value.startswith("${"):
        if fallback and fallback[2] and not value.startswith("${" + "?") and ":?" not in value:
            return f"default secret in a placeholder: {mask(fallback[2])}"
        return None
    if re.match(r"(?i)(\{\{|<|\$|#|true$|false$|none$|null$|\d+[smhd]?$|classpath:|file:)", value):
        return None
    return f"literal secret: {mask(value)}"


def git(root, *arguments):
    try:
        done = subprocess.run(["git", "-C", str(root), *arguments], capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return done.stdout if done.returncode == 0 else None


def boot_version(builds):
    for text in builds.values():
        found = re.search(r"spring-boot-starter-parent</artifactId>\s*<version>([\d.][\w.-]*)", text) \
            or re.search(r"org\.springframework\.boot[\"']\)?\s*version\s*[\"']([\d.][\w.-]*)", text) \
            or re.search(r"spring-boot-dependencies(?:</artifactId>\s*<version>|:)([\d.][\w.-]*)", text) \
            or re.search(r"<spring-boot\.version>([\d.][\w.-]*)", text)
        if found:
            return found[1]
    return None


def show(title, rows, limit):
    print(f"\n## {title} ({len(rows)})")
    if not rows:
        print("none")
    for row in rows[:limit] if limit else rows:
        print(row)
    if limit and len(rows) > limit:
        print(f"... {len(rows) - limit} more not shown: use --max 0")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("root", nargs="?", default=".")
    parser.add_argument("--only", default="", help="comma-separated: " + ", ".join(
        ["components", "endpoints", "config", "secrets", *CANDIDATES]))
    parser.add_argument("--max", type=int, default=60, help="lines per section, 0 for all (default 60)")
    parser.add_argument("--include-tests", action="store_true")
    options = parser.parse_args()
    root = Path(options.root).resolve()
    if not root.is_dir():
        sys.exit(f"Not a folder: {root}")
    known = {"components", "endpoints", "config", "secrets", *CANDIDATES}
    only = {part.strip() for part in options.only.split(",") if part.strip()} or known
    if only - known:
        sys.exit(f"Unknown category: {', '.join(sorted(only - known))}. Known: {', '.join(sorted(known))}")

    texts, builds, skipped_tests = {}, {}, 0
    for path in files_in(root):
        relative = path.relative_to(root).as_posix()
        wanted = path.suffix in CODE | CONFIG | {".xml", ".html", ".ftl", ".ftlh", ".vm", ".gradle", ".kts", ".toml", ".json",
                                                 ".ts", ".tsx", ".js", ".mjs", ".cjs", ".sh", ".sql", ".tf", ".conf"} \
            or path.name.startswith(("Dockerfile", ".env"))
        if not wanted or path.name in {"package-lock.json", "pnpm-lock.yaml", "yarn.lock"}:
            continue
        if is_test(relative) and not options.include_tests:
            skipped_tests += 1
            continue
        texts[relative] = (path, read(path))
        if path.name in {"pom.xml", "build.gradle", "build.gradle.kts", "libs.versions.toml"}:
            builds[relative] = texts[relative][1]

    version = boot_version(builds)
    boot = tuple(int(part) for part in re.findall(r"\d+", version or "")[:3])
    print(f"# Spring Boot scan: {root}")
    print(f"Spring Boot: {version or 'version not found in the build files'} | build files: {len(builds)} | "
          f"files read: {len(texts)} | test files skipped: {skipped_tests}")

    if "components" in only:
        everything = "\n".join(builds.values())
        rows = [name for name, pattern in COMPONENTS.items() if re.search(pattern, everything)]
        if "Spring Security" not in rows and "OAuth2 / JWT" not in rows:
            rows.append("NO Spring Security: every endpoint is public unless something in front of it says otherwise")
        show("components", rows, 0)

    endpoints, config, secrets = [], [], []
    candidates = {name: [] for name in CANDIDATES}
    for relative, (path, text) in texts.items():
        lines = text.splitlines()
        if path.suffix in CODE:
            for number, line in enumerate(lines, 1):
                code = line.strip()
                if code.startswith(("import ", "package ", "*", "//", "/*")):
                    continue
                if ENDPOINT.search(code):
                    endpoints.append(f"{relative}:{number}: {redact(code)[:160]}")
                for name, pattern in CANDIDATE_PATTERNS.items():
                    if pattern.search(code) or any(extra.search(code) for extra in CASE_INSENSITIVE[name]):
                        candidates[name].append(f"{relative}:{number}: {redact(code)[:200]}")
        elif path.suffix in {".html", ".ftl", ".ftlh", ".vm"}:
            for number, line in enumerate(lines, 1):
                if CANDIDATE_PATTERNS["templates"].search(line):
                    candidates["templates"].append(f"{relative}:{number}: {redact(line.strip())[:200]}")
        elif path.suffix == ".xml" and "<mapper" in text:
            for number, line in enumerate(lines, 1):
                if MAPPER_RAW.search(line):
                    candidates["sql"].append(f"{relative}:{number}: {redact(line.strip())[:200]}")
        elif path.suffix in CONFIG:
            for number, key, value in properties(path, text):
                risk = config_risk(key, value, boot)
                if risk:
                    shown = mask(value) if SECRET_KEY.search(key) else redact(value)[:80]
                    config.append(f"{relative}:{number}: {key}={shown}  <- {risk}")
                secret = config_secret(key, value)
                if secret:
                    secrets.append(f"{relative}:{number}: {key}  <- {secret}")
                if re.search(r"(^|\.)ports$", key) and re.fullmatch(r"(0\.0\.0\.0:)?[\w${}:-]*\d+(/tcp)?", value) \
                        and ":" in value:
                    config.append(f"{relative}:{number}: port {value}  <- published on all interfaces")
        elif path.name.startswith("Dockerfile"):
            if not re.search(r"(?m)^\s*USER\s+(?!root\b|0\b)\S+", text):
                config.append(f"{relative}: no USER  <- the container may run as root")
            for number, line in enumerate(lines, 1):
                if re.match(r"\s*(ARG|ENV)\s+\w*(PASSWORD|SECRET|TOKEN|KEY)\w*[= ]\S", line):
                    secrets.append(f"{relative}:{number}: {line.split('=')[0].strip()}  <- secret in an image layer")
        for number, line in enumerate(lines, 1):
            for kind, pattern in SECRET_VALUES:
                found = pattern.search(line[:4000])
                if found:
                    secrets.append(f"{relative}:{number}: {kind}: {mask(found[found.lastindex or 0])}")

    tracked = git(root, "ls-files")
    history = git(root, "log", "--all", "--diff-filter=A", "--name-only", "--format=")
    if tracked is None:
        secrets.append("! not a git repository, or git is missing: tracked files and history were not checked")
    else:
        now = {name for name in tracked.splitlines() if SENSITIVE_FILE.search(name)}
        before = {name for name in (history or "").splitlines() if SENSITIVE_FILE.search(name)} - now
        secrets += [f"{name}: sensitive file tracked by git" for name in sorted(now)]
        secrets += [f"{name}: sensitive file in git history" for name in sorted(before)]
        if git(root, "rev-parse", "--is-shallow-repository") == "true\n":
            secrets.append("! shallow clone: older git history was not checked")

    for name, rows in {"endpoints": endpoints, "config": config, "secrets": secrets, **candidates}.items():
        if name in only:
            show(name, rows, 0 if name == "endpoints" else options.max)


if __name__ == "__main__":
    main()
