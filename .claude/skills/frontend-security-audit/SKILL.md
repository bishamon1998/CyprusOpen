---
name: frontend-security-audit
description: Security audit of the React 19 / TypeScript frontend of Cyprus Open and its Express server (frontend/**) - finds exploitable XSS in map and chart tooltips, unsafe links, gaps in the API proxy, weak CSP and headers, vulnerable npm packages, secrets in the bundle and leaks of the visitor's location, and reports them with file, line, attack path and fix. Use whenever the user asks whether the frontend, a page, a component, server.mjs, the CSP or an npm dependency is safe, or says "проверь безопасность фронта", "дыры на фронте", "XSS", "уязвимости npm". For a request about the whole project or site, such as "проверь безопасность" or "аудит безопасности", use it together with springboot-security-audit, which covers the Java backend. Not for refactoring or speed.
allowed-tools: Read, Glob, Grep, Bash(git diff:*), Bash(git status:*), Bash(git log:*), Bash(git show:*), Bash(git ls-files:*)
---

# Frontend security audit

The counterpart of `springboot-security-audit` for `frontend/**`. Scope arguments, severity, confidence, the filter and
the report format are the same: read its [SKILL.md](../springboot-security-audit/SKILL.md) for them and
[false-positives.md](../springboot-security-audit/references/false-positives.md) before reporting. Report few findings
that are really there. A candidate that cannot be attacked goes under "Checked and clean" with the reason.

The audit reads code and does not change it; fix only if the user asks. Send requests only to a local instance, never to
the deployed site.

## What there is to attack

Check that this still holds, because it decides what counts as a hole:

- **The site is public and read-only.** No accounts, cookies, tokens or forms that are sent. So missing login, CSRF and
  session findings do not apply. If one of these has appeared since, the audit has to cover it from scratch.
- **Untrusted data comes from outside sources**, not from visitors: names, addresses and links from OpenStreetMap,
  Wikimedia Commons, data.gov.cy and other feeds. Anyone can edit the first two. The backend passes them to the pages.
- **Worth protecting**: the visitor's browser (a script or a fake form on this domain), the visitor's location, and the
  backend paths that are not meant to be public.

## 1. Data that becomes HTML

React escapes what it renders. Leaflet and ECharts do not: **they insert strings as HTML**, and neither TypeScript nor the
build says anything.

```sh
cd frontend
grep -rnE 'dangerouslySetInnerHTML|innerHTML|outerHTML|insertAdjacentHTML|document\.write|srcDoc|DOMParser|eval\(|new Function' src
grep -rnE 'bindTooltip|bindPopup|setContent|divIcon|html:|attribution:|formatter|<br' src
```

| Sink | Safe | Hole |
| --- | --- | --- |
| Leaflet `bindTooltip`, `bindPopup`, `divIcon({ html })`, `attribution` | An element filled through `textContent`, as in `MapView.tsx`, or a constant text | A string with a name from the API |
| ECharts `tooltip.formatter` that returns a string | Numbers, dates, `t("key")`, or `echarts.format.encodeHTML(name)` | A name, category or series key from the API in the string. The default tooltip escapes; an own `formatter` does not. |
| `dangerouslySetInnerHTML` | Not used here | Any use with data |

Follow every value back to its source, through the backend if needed. A key that the backend takes from a fixed list is
safe; a text it copies from the feed is not. Remember helpers with a fallback: `countryName()` returns an unknown key
unchanged.

## 2. Links and images from data

```sh
grep -rnE '(href|src)=\{' src
```

- React 19 refuses `javascript:` in `href`. `element.href = …`, `window.open` and `location.assign` do not.
- `https:` alone does not make a link good: a link from a feed that visitors take for an official one ("book an
  appointment") should lead to the expected host. See whether the backend checks it.
- Values placed in a URL go through `encodeURIComponent` or `URLSearchParams`.

## 3. The server (`server.mjs`)

```sh
node .claude/skills/frontend-security-audit/scripts/probe.mjs   # from the repository root, a few seconds
```

It starts `server.mjs` with a stand-in for the backend on free local ports and prints the security headers and which
paths and methods reach the backend. Needs only `pnpm install`. Then read:

- **Proxy.** It compares the start of the path as written and passes `..`, `%2e%2e` and `..;` on. That alone is not a
  hole: Spring MVC matches the path as written, too. Fourteen spellings of `/api/v1/parking/../../../actuator/health`
  got 404 or 400 from the real backend in December 2026. Check again when Spring Boot gets a new major version, another
  proxy stands in between, or a filter in the backend decides by path.
- **What the backend offers behind the proxy**: `management.endpoints.web.exposure.include` and the controllers. A new
  internal endpoint must not start with a public prefix.
- **CSP.** No `unsafe-inline` or `unsafe-eval` in `script-src`, no wildcard hosts. It stops an injected script, but not
  injected HTML such as a fake form, so it lowers the severity of a hole from section 1 and does not remove it.
- **Express.** Files only from `dist`, no request data in a file path or redirect, no error text in a response.
- `/map-config.json` is public: a tile URL with a paid key in it is visible to everyone.

## 4. Packages, secrets, image

```sh
(cd frontend && pnpm audit)                                     # all, including the build
(cd frontend && pnpm audit --prod)                              # what is installed in the image
grep -rnE 'import\.meta\.env|VITE_|process\.env' frontend/src   # ends up in the bundle, so nothing secret
git ls-files frontend | grep -iE '\.env|\.pem|\.key|\.map$'
```

- For each advisory check whether the vulnerable function is used here. "Affected version" and "exploitable here" are
  different statements. If the registry cannot be reached, report packages as **not checked**, never as clean.
- New packages: is the name the real one, does it run a build script on install?
- `Dockerfile`: runs as `USER node`, lockfile is frozen, nothing secret in `ARG`, `ENV` or `dist`.

## 5. The visitor's data

- The position from `useBrowserLocation` stays in the browser. It must not appear in a request to the backend, a link, a
  log or storage. `googleDirections()` takes the destination only.
- `localStorage` holds the language and the folded categories. What is read back is checked, not trusted.
- `connect-src 'self'` and `img-src` list every host that learns the visitor's address. A new one needs a reason.

## Confirm before reporting

- **HTML injection**: put `<b id="canary">x</b>` into the value in a local run, open the tooltip or page and look for
  `#canary` in the DOM. No element means no hole. The local stack is described in
  [refactor-frontend](../refactor-frontend/SKILL.md).
- **Proxy**: `probe.mjs` has only a stand-in for the backend, so `passed on` is a candidate. Send the same path to the
  local stack with `curl --path-as-is`, and compare with the answer that the backend gives to the inner path directly.
  Without that content in the answer there is no hole.

## Fixing, when asked

One hole per commit, in the style of the file. Prove it both ways: the canary or the probe shows the hole before and not
after. Then run `pnpm build` and `pnpm test:e2e`, since a stricter CSP or proxy breaks pages silently: tiles, chart styles
and photos disappear without a failed build.

The repository is public: an open hole goes to the user in the chat, never into a commit, issue or pull request.
