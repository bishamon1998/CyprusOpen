---
name: refactor-frontend
description: Refactor the React 19 / TypeScript frontend of Cyprus Open (frontend/**) without changing behavior - split large components, extract hooks and shared components, remove duplication, simplify state and conditions, rename, move code between sections, delete dead code or CSS. Use whenever the user asks to refactor, clean up, simplify, restructure or deduplicate frontend, React, TypeScript or CSS code, or says "отрефактори фронт", "почисти код", "упрости компонент", "убери дублирование", "разбей компонент", "вынеси в хук", even if they only name a component such as Beaches or StatisticCard. Not for new features, redesign, bug fixes, dependency upgrades or the Java backend.
---

# Refactor the React frontend

Change how the code is written, not what the visitor gets. Every page must look, read and react the same before and
after, in English, Russian and Greek, on a phone and on a desktop.

## Rules

1. **Record first.** Get a green run and a snapshot before the first edit; without them there is nothing to compare with.
2. **Small steps.** One refactoring at a time, checks after each, so a failure points at one change.
3. **Nothing else in the diff.** No features, restyling, dependency bumps or reformatting of untouched lines. If you
   find a bug, keep the behavior and report it: fixing it silently hides a behavior change in a "no behavior change" commit.
4. **A reason for every change.** Name the problem it solves. If code is only different from your taste, leave it.

## Process

1. **Read** the component, everything that imports it (`grep` the whole `frontend/src`), its CSS file and the lines of
   `scripts/check-app.cjs` that open its page.
2. **Name the problems** (see the table below) and check each against [Contracts](#contracts-the-build-does-not-catch).
3. **Decide whether to ask.** Go ahead when the change stays inside one section folder and keeps all contracts. Show a
   short plan (problem, files, steps, risk) and wait for a yes when it adds or changes something shared (`components/`,
   `hooks/`, `geo/`, `format.ts`, `i18n.tsx`, `styles.css`), moves code between sections, or affects a contract.
4. **Baseline**: start the stack, run the e2e check, record a snapshot into `before`.
5. **Cover the gap.** The snapshot opens each page, searches and selects the first result. If the code you will change
   shows up only elsewhere (a filter, another kind of place, an error state), add that step to `scripts/check-app.cjs`
   and see it pass on the old code. Do not edit existing assertions: needing to means the behavior changed.
6. **Refactor** step by step; after each step `pnpm build`, a snapshot into `after`, and `diff -rq`.
7. **Finish** with the unused-code check, the e2e check and a last snapshot, then read the whole diff once more for
   lost comments, `aria-*` and `lang` attributes.

## Running the checks

There are no unit tests and no linter. **`pnpm build` checks types only**: every contract below can be broken while it
stays green, and most of them stay green in the e2e check too. The snapshot sees most of the rest.

Start the stack once, from the repository root (about 1 min; needs Docker and JDK 25). It has its own project name, port
and database, so it does not touch the developer's running application or data. The passwords are CI's dummy values.

```sh
# Repeat these lines in every new shell: each Bash call starts without them.
export POSTGRES_ADMIN_PASSWORD=unused-ci-admin STATISTICS_DB_PASSWORD=unused-ci-statistics \
  PARKING_DB_PASSWORD=unused-ci-parking PHARMACIES_DB_PASSWORD=unused-ci-pharmacies \
  TEST_FRONTEND_PORT=3100 APP_URL=http://localhost:3100
SKILL=.claude/skills/refactor-frontend
OUT=/tmp/refactor-frontend   # any directory outside the repository
stack() { docker compose -p cyprus-open-refactor -f docker-compose.yml -f docker-compose.test.yml -f $SKILL/stack.yml "$@"; }
```

```sh
(cd frontend && pnpm install --frozen-lockfile && pnpm build)
./mvnw -B -ntp -q -T 1C -pl backend/app -am package -DskipTests
stack up -d frontend backend
# The refresh jobs fill the empty database from the fixture servers.
for path in parking pharmacies beaches air-quality nature services recycling; do
  timeout 60 sh -c "until curl -fsS $APP_URL/api/v1/$path 2>/dev/null | grep -q '\[{'; do sleep 1; done" || echo "$path has no data"
done
```

Then:

```sh
node $SKILL/scripts/snapshot.cjs $OUT/before             # before the first edit, about 30 s
(cd frontend && pnpm test:e2e)                           # before the first edit and at the end, about 45 s

# After each step
(cd frontend && pnpm build) && rm -rf $OUT/after && node $SKILL/scripts/snapshot.cjs $OUT/after && diff -rq $OUT/before $OUT/after

# At the end: unused imports and variables, which the build does not report. Compare with the list before your change.
(cd frontend && pnpm exec tsc --noEmit --noUnusedLocals --noUnusedParameters)

stack down -v
```

Two snapshots of the same build are identical byte for byte, so every difference comes from the change:

- `*.html`, `*.png`: text, markup or look changed. Expected only when the refactoring changes markup on purpose; say so.
- `*-facts.json`: `scriptKilobytes` may move by a few; tens mean that a library moved into another chunk. Any other
  fact that changed is a broken contract.

Keep the stack running between `before` and `after`, and take both on the same day: the pages show dates.
Playwright needs a browser: `pnpm exec playwright install chromium`. In a cloud container with one preinstalled, set
`PLAYWRIGHT_MODULE_PATH=$(cd / && node -p "path.dirname(require.resolve('playwright/package.json'))")` instead; there
also run `apt-get install -y openjdk-25-jdk-headless`, `export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64` and start
`dockerd` in the background. If the stack cannot run at all, say so; do not call the refactoring verified.

## Contracts the build does not catch

These look like internal details but something else depends on them.

| Contract | Why it breaks | Caught by |
| --- | --- | --- |
| `useMemo` / `useCallback` around `points`, `lines`, `bounds` and `labels` for `MapView`, and `option` for `Chart` | Their effects depend on object identity. Without the memo every click rebuilds all markers. | snapshot: `markersAddedBySelecting` |
| Components are declared at module level | A component declared inside another one is a new type on each render: React remounts it and an input loses focus after every letter. | snapshot: `typed`; e2e uses `fill()` and passes |
| What the first page imports: `App.tsx`, `format.ts`, `i18n.tsx`, `PageTitle`, `Statistics` | `geo/coordinates` imports Leaflet, `components/map/*` and `components/Chart` are as heavy. One value import from shared code adds 150 kB to every page. `import { type Position }` costs nothing. Page components stay default exports behind `lazy()`. | snapshot: `scriptKilobytes` |
| Storage keys: `cyprus-open-language`, `cyprus-open-statistics-collapsed` | Visitors have them saved. A renamed key forgets their language and folded categories. | snapshot: `localStorage` |
| CSS classes built from strings: `"tone-" + tone`, `"quality-" + quality`, `"tone-…-tile"` | `grep` for `tone-very-poor` finds only CSS, so the rule looks dead. Search for the prefix before deleting. The values come from the backend (`very-poor`) or from `api.ts`. | snapshot, only for values in the test data |
| Names shared by CSS and TypeScript: `mouflon-wiggle` in `motion.css` and `PageTitle.tsx`, colors in `air.css`, `map.css` and `AirTrend.tsx` | After renaming the keyframes the wiggle never ends. | snapshot: `wiggleEnds` |
| Message keys built from strings: `("cause" + n) as MessageKey` in `cards.ts` | The key looks unused. Without it the whole card shows an error. Search for the prefix, too. | both, where a page shows it |
| Types in `api.ts` | `get<T>()` is a cast, not a check. A renamed field compiles and reads as `undefined`. Names must match the backend's response records. | both, where a page shows it |
| Class names and English labels used in `scripts/check-app.cjs` | They are the selectors of the e2e check. | e2e |
| `queryKey`, `staleTime`, `refetchInterval` and the checks that throw in `api.ts` | They decide when data is loaded again, for example while the first import after a deploy is still running. | **nothing**: compare by reading |
| Page paths | Listed in `navigation.ts`, `App.tsx` and `server.mjs`; people have links to them. | both |

If one of these must change, stop and ask: that is a change for visitors, not a refactoring.

## Problems and fixes

| Problem | Fix here |
| --- | --- |
| Duplicated JSX | Look for an existing component first: `components/tool/Tool.tsx` (`ToolWorkspace`, `ToolFilters`, `ResultsPanel`, `ResultsMessage`, `ResultRow`, `SelectedResult`, `ShowMore`, `SourceAttribution`, `ExternalLink`), `SegmentedControl`, `InfoPopover`, `PageTitle`, `SoftTile`. Map tools share new parts through `Tool.tsx`. |
| Duplicated logic | `format.ts` (dates in Cyprus time, distances), `geo/` (areas, `townOf`, `distance`, `googleDirections`), `useMapLabels`, `useBrowserLocation`, `api/http.ts`. Otherwise a hook in `hooks/`, or in the section if only that section needs it. |
| Component too long | Split along what changes for different reasons, as `parking/` does: `Parking` keeps the state, `ParkingFilters`, `ParkingMap` and `ParkingResults` get props. Move state down when only one part uses it. |
| Calculation inside a component | A pure function at module level or in a section file, as in `statistics/series.ts`, `calendar.ts` and `profiles.ts`. |
| State copied from other state or props, `useEffect` that only calls a setter | Calculate it while rendering; `useMemo` when it is large or passed to `MapView` or `Chart`. |
| Several booleans for one status | A union with `status`, as `ChartState` in `ChartCard.tsx`. |
| Nested ternaries in JSX | A lookup such as `Record<Level, MessageKey>`, or early returns in a small component. |
| Shared component that grew flags for each caller | Put the code back into the callers, then extract only what is really the same. |
| Repeated URL or text | `sources.ts` for external addresses; `locales.ts` for texts, in all three languages. |
| Dead code | Delete it after a `grep` over `frontend/src`, `frontend/server.mjs` and `scripts/`, including the string prefixes above. |

Similar shape is not duplication by itself. The map tools look alike but differ on purpose: trails have their own
directions text, a dog beach without coordinates is searched by name, Parking drops the selection when a filter hides
the place while the other tools keep it. Compare every caller, and leave out the ones that differ rather than adding a
flag for them.

## Keep the project's style

Each section is a folder: `Section.tsx` (default export), `api.ts` (types and one `useX()` query hook), `section.css`.

- Function components with named exports and inline prop types; `type`, not `interface`; `import { type X }`.
- Double quotes, two spaces, semicolons; most lines stay within 120 characters.
- All visible text goes through `t("key")`; Greek source text has `lang="el"`; icons have `aria-hidden="true"`; external
  links have `target="_blank" rel="noopener noreferrer"`.
- Leaflet and ECharts objects live in refs and are created in effects with a cleanup. `StrictMode` runs effects twice in
  development, so a missing cleanup shows up as a second map or doubled markers.
- Comments explain why ("2024 is a leap year, so 29 February formats too"). Move them together with the code they
  explain.

Do not add layers the project does not have: a state library, CSS modules or a UI kit, `index.ts` re-export files,
container components that only pass props through, a context for one page, a linter or a unit-test suite. They add code
without solving a problem here.

## Report

Tell the user, briefly:

- what was wrong and what changed, by file;
- the results: e2e before and after, what differs between the snapshots, and which commands were run;
- small behavior differences, even harmless ones;
- bugs or further candidates you noticed and left alone.
