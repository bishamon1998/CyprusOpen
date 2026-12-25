---
name: make-it-good
description: Run every skill of this project one after another - security audit, optimization and refactoring of the backend and the frontend, and any skill added later - fix what they find and open one pull request. Use whenever the user writes "сделай хорошо", alone or with a target such as "сделай хорошо NatureParser" or "сделай хорошо фронт", or asks to run all skills at once ("прогони все скиллы", "make it good"). Not when the phrase is only part of another request, such as "сделай хорошо читаемый график", and not when one kind of work is asked for (only faster, only safer, only cleaner) - use that skill directly.
---

# Make it good

"Сделай хорошо" means: go through all the project's skills, fix what is worth fixing, and open a pull request, without
asking at every step. The phrase is the user's request for the commits, the push and the pull request. It is not a
request to merge or deploy.

## Scope

1. **A target is named**: that class, page, module or side (backend, frontend).
2. **Otherwise, unfinished work**: uncommitted changes, or commits that are not in `origin/main` yet. Commit
   uncommitted work first, as it is and on its own, so that the improvements can be told apart from it.
3. **Otherwise the whole project.** Take the most valuable one to three items per skill and list the rest. A pull request
   that touches everything cannot be reviewed.

Say in one line which scope you took, then start. Never work on `main`: use the branch the session was given, or a new one
from `origin/main`.

## Order

List the skills that exist now with `ls .claude/skills/*/SKILL.md`, since new ones may have been added. Load each with
the Skill tool when its turn comes and follow it as written; do not work from memory of what it says.

| # | Skill | Why here |
| --- | --- | --- |
| 1 | `springboot-security-audit`, `frontend-security-audit` | Their fixes matter most and change behavior, so the later steps must see them. Here the user has asked for the fixes, not only for the report: fix the findings, each with a test. |
| 2 | `optimize-code` | May change the shape of the code, so it comes before cleaning up. |
| 3 | `refactor-java`, `refactor-frontend` | Clean up code that has reached its final shape. |
| – | any other skill | Before step 3 if it changes behavior, after it if it only checks or describes. |

Skip a skill only when nothing in scope belongs to it, and name it in the report. "Looked, nothing worth changing" is a
good result: do not invent changes so that every skill has a commit.

- One commit or more per skill, never one commit for several: each must be easy to review and to revert.
- Take a skill's containers down before the next one starts. Another running stack spoils the measurements.

## When a skill says to ask

The user expects to come back to a pull request, not to a question. So where a skill says to ask or to wait for a yes
(stored or served names, shared classes, memory limits, caching rules, visible changes), **do not make that change**.
Put it into the report as a proposal with its gain and risk, and go on. The phrase is not that yes.

Stop and ask only if nothing at all can be done without an answer.

## Before the pull request

1. Run the full checks once more on the final code, even if each step was green, because the steps affect each other:
   - backend changed: `./mvnw -B -ntp -T 1C -pl backend/app -am verify` (not `test`, which runs nothing);
   - frontend changed: `pnpm build` and the e2e check from `refactor-frontend`;
   - something was made faster: `bench.py compare` for that metric again, since a refactoring can lose the gain.
2. Read the whole diff against `origin/main`. Remove anything no step can explain, and temporary files.
3. If a check fails and cannot be fixed, revert the commit that broke it and report that.

## Pull request

- Nothing changed: open none, and say so.
- The branch already has an open pull request: push to it and update its description. Otherwise open one into `main`.
- In English, like the rest of the repository: what changed by skill, the numbers before and after, the checks that ran and
  those that did not.
- **The repository is public. Never describe a hole that is not fixed yet**, in the pull request, a commit or a comment:
  tell the user in the chat only. For a hole that is fixed, say what was corrected, without the steps to exploit it:
  the site stays exposed until the deployment is finished.
- Do not merge. Merging deploys to production, so that is the user's decision.

## Report

In the user's language, short:

1. The link to the pull request.
2. A table: skill, what was done, proof (test, number), or why nothing was changed.
3. Holes that are still open, if any, most dangerous first. In the chat only.
4. Proposals that need the user's yes, each in one line.
5. What was not checked.
