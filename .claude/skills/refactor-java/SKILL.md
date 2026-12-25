---
name: refactor-java
description: Refactor the Java 25 / Spring Boot 4 backend of Cyprus Open (backend/**) without changing behavior - split long methods and classes, remove duplication, reuse shared helpers, simplify conditions, rename, move code between classes or modules, delete dead code. Use whenever the user asks to refactor, clean up, simplify, restructure or deduplicate backend Java code, or says "отрефактори", "почисти код", "упрости", "убери дублирование", "разбей класс", even if they only name a class such as NatureParser. Not for new features, bug fixes, database migrations or the React frontend.
---

# Refactor the Java backend

Change how the code is written, not what it does. The same requests, the same stored data and the same upstream files
must give the same results before and after.

## Rules

1. **Tests first.** Get a green run before the first edit; otherwise a later failure tells you nothing.
2. **Small steps.** One refactoring at a time, tests after each, so a failure points at one change.
3. **Nothing else in the diff.** No features, dependency bumps or reformatting of untouched lines. If you find a bug,
   keep the behavior and report it: fixing it silently hides a behavior change in a "no behavior change" commit.
4. **A reason for every change.** Name the problem it solves. If code is only different from your taste, leave it.

## Process

1. **Read** the class, its callers (`grep` the whole `backend/`), its `*IT` test and the fixtures it uses.
2. **Name the problems** (see the table below) and check each against [Contracts](#contracts-tests-may-not-catch).
3. **Decide whether to ask.** Go ahead when the change stays inside one package and keeps all contracts. Show a short
   plan (problem, files, steps, risk) and wait for a yes when it adds a shared class or base class, touches
   `common-library`, moves code between modules, or affects a contract.
4. **Baseline**: run the targeted test and note `Tests run: N`.
5. **Cover the gap.** If the tests do not exercise the code you will change, add a case to the module's `*IT` first
   and see it pass on the old code. Do not edit existing assertions: needing to means the behavior changed.
6. **Refactor** step by step, with the targeted test after each step.
7. **Finish** with the full run, then read the whole diff once more for lost comments, annotations and unused imports.

## Running the tests

All tests are `*IT` classes run by Failsafe. **`./mvnw test` runs zero tests and still prints `BUILD SUCCESS`**, so
always use `verify`.

```sh
# After each step: one test class (about 30 s)
./mvnw -B -ntp -pl backend/places-service -am verify -Dit.test=NatureApiIT -Dfailsafe.failIfNoSpecifiedTests=false

# Before finishing: every module and the assembled application (about 1 min)
./mvnw -B -ntp -T 1C -pl backend/app -am verify
```

Read the output instead of trusting the exit code: the total `Tests run: N` must not be lower than in the baseline,
with `Failures: 0, Errors: 0, Skipped: 0`.

The full run is not optional. Module tests start one module with one database, so they cannot see wiring mistakes
that appear when `backend/app` starts all three together.

Tests need JDK 25 and a running Docker daemon (Testcontainers). In a cloud container without them:
`apt-get install -y openjdk-25-jdk-headless`, `export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64`, and start
`dockerd` in the background. If the tests cannot run at all, say so; do not call the refactoring verified.

## Contracts tests may not catch

These look like internal details but something outside the class depends on them.

| Contract | Why it breaks |
| --- | --- |
| Components of `*Snapshot` records, `ParkingDirectory.Snapshot` and their nested records | They are the **stored JSONB format**. After a rename, documents already in the database read as `null` and the API can answer 500 until the next import, which for some sources is a month away. Tests start with an empty database and stay green. |
| Components of controller response records, and any `*Snapshot` record a controller returns directly | Component names are the JSON keys read by `frontend/src/<section>/api.ts`. |
| `@Qualifier(XDatabase.JDBC)`, `@Transactional(XDatabase.TRANSACTIONS)`, `@DependsOn(XDatabase.LIQUIBASE)` | The application has three databases. Without the qualifier module tests pass and the application does not start. `@DependsOn` makes migrations run before the first query. |
| Exception types: `RestClientException` → `UNAVAILABLE`, `IllegalArgumentException` → `INVALID` | `*Sync.refresh()` maps them to a `RefreshResult`. A parser that throws another type skips that mapping. |
| `store.replace(...)` only after download and parsing succeed | A failed refresh must keep the previous data. |
| `RefreshJob.name()`, property keys, environment variable names | Keys in `cyprus-open-refresh.properties`, `*-service.properties` and the production settings. |
| Files in `db/changelog/` | Liquibase stores checksums of applied changesets. Never edit, rename or move them. |
| Package names and the class passed to `ModuleDatabase.liquibase` | `scanBasePackages`, `AutoConfiguration.imports` and the changelog lookup by the module's jar. |

If a stored or served name really must change, stop and ask: that is a migration, not a refactoring.

## Problems and fixes

| Problem | Fix here |
| --- | --- |
| Duplicated code | Look for an existing helper first: `CsvTable`, `FilesClient`, `JsonDocumentStore` (places), `Upstream`, `XmlDocumentReader`, `CyprusBounds`, `Countries`, `RefreshResult.combine` (common-library). Compare edge cases before replacing: empty file, byte order mark, quotes, blank lines, missing column, exception type. |
| Long method | Extract private methods named after the result (`trails`, `placemarks`), `static` when they use no fields. |
| Class with several jobs | Split along the module's pipeline (below), or extract a package-private class for one idea, as `SearchArea` does for photo search. |
| Nested conditions | Guard clauses: `if (name == null) continue;` |
| Many parameters, or values that travel together | A record, nested in the class that owns it, such as `NatureParser.Files`. |
| Magic number or repeated string | `XConstants` with a comment on where the value comes from; a `private static final` when one class uses it. |
| Type code in strings and `switch` | An enum with the data in it, such as `Pollutant` or `District`. Keep the string values that are stored or served. |
| Dead code | Delete it after a `grep` over `backend/`, including tests, properties and `AutoConfiguration.imports`. |

Similar shape is not duplication by itself. The `*Sync` classes look alike because they follow one pattern; merge them
into a base class only if the user agrees to it.

## Keep the project's style

Each source follows one pipeline, one class per role in one package:
`XClient` (HTTP) → `XParser` (bytes to records, validation) → `XSnapshot` → `XStore` (SQL) with `XSync` (the
`RefreshJob`) driving it, and `XController` serving stored data only. Shared numbers and names are in `XConstants`.

- Classes and methods are package-private; `public` only when another package uses them.
- Immutable data is a `record`; locals use `var`; one-line guards have no braces; lines stay within 120 characters.
- Constructor injection: `@RequiredArgsConstructor(onConstructor_ = @Autowired)`, or a written `@Autowired`
  constructor when a parameter needs `@Qualifier` or `@Value`.
- Time comes from the injected `Clock`; case conversion uses `Locale.ROOT`.
- Jackson 3: `tools.jackson.*`, `JsonMapper`, unchecked `JacksonException`. SQL goes through `JdbcClient`.
- `@Transactional` works through a proxy: do not make the method `private` or `final`, or call it from its own class.
- Comments explain oddities of the official sources ("Governor's Beach has the two names in each other's fields").
  Move them together with the code they explain; they are the only record of why it is there.

Do not add layers the project does not have: one-implementation interfaces, service or mapper classes that only pass
calls through, JPA, MapStruct, Mockito or unit-test suites. They add code without solving a problem here.

## Report

Tell the user, briefly:

- what was wrong and what changed, by file;
- the test result: `Tests run` before and after, and which command was run;
- small behavior differences in edge cases, even harmless ones such as a changed log message;
- bugs or further candidates you noticed and left alone.
