---
name: optimize-code
description: Make Cyprus Open faster or lighter - slow endpoints and SQL, imports, memory use, start-up time, page load, bundle size, sluggish maps and charts - by measuring, finding the real bottleneck, fixing it and keeping only what the numbers prove. Covers the Java 25 / Spring Boot backend, PostgreSQL and the React frontend. Use whenever the user asks to optimize or speed up code, asks why something is slow, heavy or eats memory, mentions performance, latency, bundle size, Lighthouse or Web Vitals, or says "оптимизируй", "ускорь", "тормозит", "долго грузится", "почему медленно", "много памяти", even if the fix looks obvious or they only name a class or page. Not for readability clean-ups (refactor-java) or security checks (springboot-security-audit).
license: MIT
---

# Optimize the code

Based on [`performance-optimization`](https://github.com/addyosmani/agent-skills/tree/main/skills/performance-optimization)
by Addy Osmani (MIT, see `LICENSE`): the same loop of measure, identify, fix, verify, guard, and the same rule that a
neutral change is reverted. The tools, traps and limits below are this project's own.

An optimization is a guess until it is measured. Unmeasured ones pile up as complexity that bought nothing, so the
result of this skill is either a proven improvement or an honest "not worth changing".

## What the user wants

- **A target is named** (class, endpoint, page): run the whole loop on it. If it turns out not to be the bottleneck, say
  so and show what is.
- **No target** ("optimize the project"): do steps 1 and 2 over the main endpoints and pages, then give a ranked list
  with numbers, expected gain and risk. Ask which to fix; do not change ten things at once.
- **Only clean-up is meant** ("optimize" is often used for "tidy up"): use `refactor-java` for Java.

What matters here, in order: how pages load and react on a phone, response size, backend memory (Railway bills it), then
time per request. Traffic is low, so throughput under load is not a goal.

## 1. Measure

`scripts/bench.py` runs the real build with the production JVM flags on real data, in its own Docker containers and
database; the development database is not touched. `scripts/page.cjs` loads a page as a mid-range phone on slow 4G.

```sh
B=${CLAUDE_SKILL_DIR}/scripts
./mvnw -B -ntp -T 1C -pl backend/app -am package -DskipTests      # after every backend change
(cd frontend && pnpm install --frozen-lockfile && pnpm build)     # after every frontend change; prints gzip sizes

python3 $B/bench.py load                          # once, about 2 min: imports from the official sources
python3 $B/bench.py up                            # after every build; prints start-up time and memory
python3 $B/bench.py http before /api/v1/nature    # about 45 s per path
node $B/page.cjs before-page /nature --shot       # LCP, CLS, main-thread blocking, KB; --click ".result-list button" times a click
python3 $B/bench.py sql statistics "EXPLAIN (ANALYZE, BUFFERS) SELECT ..."
```

- **Use real data, not the test fixtures.** Fixtures hold a few rows (11 recycling points instead of 705), so timings on
  them say nothing. `load` names every source it could not import: do not draw conclusions about those pages. Photos of
  nature sites are never loaded.
- **For one class** (a parser, a mapping) write a small `main` that prints `metric value` lines, in the package of the
  class so that it sees package-private code, and **outside the repository**. Then `bench.py java before /tmp/XBench.java`.
  Feed it a full-size file: imports are dominated by download time and deliberate pauses, so check first that parsing
  matters at all.
- Run one measurement at a time, with nothing else busy on the machine.
- Look at the `--shot` screenshot once: an error page also loads fast. "Map unavailable" is expected, since tiles are
  blocked on purpose.

Needs Docker, Python 3 and JDK 25. In a cloud container: `apt-get update && apt-get install -y openjdk-25-jdk-headless`,
`export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64`, `npm install --global pnpm@11.25.0`, and start `dockerd` in the
background. If measuring is impossible, say so and offer the change as a hypothesis, not as an improvement.

## 2. Identify

Find where the time goes before choosing a fix. Split it: SQL (`EXPLAIN`), Java (request time minus SQL), network (gzip
bytes), browser (blocking time).

| Symptom | Look at |
| --- | --- |
| One endpoint slow | The query plan first. Then the round trip JSONB → records → JSON that every request repeats. |
| Every endpoint of one module slow or 500, "Connection is not available" | A leaked connection: `JdbcClient ... .query(...).stream()` keeps its connection until the stream is closed. Read with `.list()`. Raising the pool only delays it. |
| Import slow or out of memory | `Refresh <job>: ... in N ms` in the log; cells or rows held in memory at once under `-Xmx384m`. |
| Page slow to appear | KB received and requests; which chunk `pnpm build` shows as large and whether the first page needs it. |
| Page appears but is sluggish | Blocking time: many ECharts instances created at once, Leaflet markers rebuilt because a prop is a new array or function on each render. |

## 3. Fix

Fix the one thing step 2 found, with the smallest change that does it. Prefer, in this order: do less work, do it once
(at import instead of per request), do it later (when visible), and only then do it faster.

- **SQL.** The tables with documents have one row, so an index cannot help them. For `observation`, `duty_entry` and
  `air_quality_history`, check that the primary key is used before adding an index. A new index is a new Liquibase
  changeset, justified by the plan before and after.
- **Caching.** Data changes only when a job stores it, so a cache is dropped on `store.replace(...)`, not by a timer. It
  costs memory all the time to save a few milliseconds a few times a day: compare both numbers.
- **React.** Keep references stable where the profile shows a costly child (`MapView`, `Chart`). `memo` and `useMemo`
  everywhere are a cost, not a fix.
- **Java micro-tuning** (streams to loops, `StringBuilder`, presized lists) almost never shows up in a request here. Skip
  it unless a measurement points at that very line.

### Slow or missing on purpose

Changing any of these is a decision for the user, not an optimization:

| What | Why |
| --- | --- |
| Pauses between requests to CYSTAT and Wikimedia, no parallel downloads | The sources answer 429 to bursts. |
| 16 request threads, 4 connections per module, 384 MB heap, Serial GC, C1 only | Railway bills memory. A speed-up that needs more memory must state how much. |
| `Cache-Control: no-store` on current data | A new import must show at once. An `ETag` keeps that; `max-age` does not. |
| No gzip in Express or Spring | Cloudflare compresses in production (`page.cjs` imitates it), so users already get small responses. |
| Tiles: `keepBuffer: 0`, `updateWhenIdle`, no prefetch | OpenStreetMap tile policy. For the same reason never let a benchmark request tiles. |
| `index.html` with `no-cache`, no inline `<script>` or `<style>` | Deploys must be picked up; the Content-Security-Policy forbids inline code. |

The contracts in [refactor-java](../refactor-java/SKILL.md#contracts-tests-may-not-catch) hold here too: stored JSONB
names, response names, qualifiers, applied changesets, "a failed refresh keeps the old data".

Never load-test the public site. Reading headers with one request is fine.

## 4. Verify: keep or revert

Rebuild, `up`, measure again under a new name with the same command, then:

```sh
python3 $B/bench.py compare before after
```

It calls a change BETTER only when all five rounds beat all five earlier rounds and the median gains 10%.

| Result | Action |
| --- | --- |
| The target metric is BETTER, nothing important is WORSE, tests pass | Keep |
| Within noise, or WORSE | Revert, even though it is already written |
| BETTER, but a test fails or had to be edited | Revert |
| `RESPONSE CHANGED` | Revert, unless the change is explained and the user accepts it. Order counts: series and their `lowReliability` indexes follow the SQL order. |

One change per measurement, otherwise nobody knows which one helped.

Then run the tests. All backend tests are `*IT`: `./mvnw test` runs none of them and still succeeds.

```sh
./mvnw -B -ntp -T 1C -pl backend/app -am verify      # Tests run: N must not drop; 0 failures, 0 skipped
```

For the frontend, `pnpm build` checks types. `pnpm test:e2e` needs the stack of `docker-compose.test.yml` with its
fixtures (see `.github/workflows/ci.yml`), not the benchmark stack; if it did not run, say so.

Finish with `python3 $B/bench.py down` (`--data` also deletes the benchmark database) and delete temporary bench files.

## 5. Guard and record

- If the gain is easy to lose by accident, leave a comment at that line with the reason, or a test for the cause (the
  number of queries, the payload shape). Do not add timing assertions: they fail at random in CI.
- Put before and after numbers in the commit message. Record failed attempts too, in the pull request or the report, and
  look through `git log` for earlier ones: a reverted idea leaves no trace and gets tried again.

## Report

In the user's language, short:

1. **Result**: metric, before → after, conditions. Or "no change is worth making", with the numbers.
2. **Cause**: what took the time, and the proof (plan, profile, sizes).
3. **Change**: files, and what it costs (memory, complexity, staleness).
4. **Attempts**, kept and reverted alike. For example:

   | Idea | Before → after | Verdict |
   | --- | --- | --- |
   | Sort `observation` with `COLLATE "C"` | 42 → 36 ms | reverted: the order of series in the response changed |
   | Let the planner use the primary key (`random_page_cost = 1.1`) | 42 → 18 ms | works, same response; a database setting, so the user decides |

5. **Not checked**: missing sources, tests that did not run.
