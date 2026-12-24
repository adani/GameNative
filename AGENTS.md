# Agent instructions

## pstack

This repo vendors [pstack](https://github.com/backnotprop/pstack) under `.agents/`. `<pstack>` in pstack skills means `.agents/` (it holds `skills/`, `docs/`, and `agents/`).

- Antigravity name mapping: read `.agents/docs/harness/antigravity.md` once per session before running a pstack skill that spawns subagents or names Cursor tools.
- Model choices per role: `.agents/pstack-models.md` (copy it to `~/.agents/pstack-models.md` if that file is missing). Re-run `/setup-pstack` to change them.
- Antigravity has a built-in `/swarm`. For pstack's swarm, read `.agents/skills/swarm/SKILL.md` directly.

### When to route a task to poteto-mode

Run the **poteto-mode** skill (read `.agents/skills/poteto-mode/SKILL.md` and follow it) when the task is **any** of:

- A bug fix that needs a reproduction or root cause, not just an obvious one-line correction.
- A new feature or a change in behavior that touches more than one file or crosses a module boundary.
- A refactor, a migration, or a performance problem.
- A question that needs an investigation across the codebase or its history ("how does X work", "why was Y built this way").
- Driving a PR or a stack of PRs: review threads, CI, shipping, or overnight or autonomous runs.
- Work that spans several phases or PRs.

Do **not** route to poteto-mode. Do the task directly when it is **any** of:

- A typo, a rename, a version bump, a one-line config or string change, or a small docs edit.
- A factual question you can answer from one or two files.
- Running a command, a build, or a test and reporting the result.
- A change the user describes exactly, file by file, with nothing left to design.

User overrides:

- `/poteto-mode` or "use poteto-mode" in the message always routes to it.
- "quick", "no poteto", or "just do it" in the message always skips it.

When unsure, say in one line which way you routed the task and why, and go on.

## Build flavors

The `legacy` flavor is the primary Android build target for this fork.

- Target `legacy` by default for features, bug fixes, builds (`:app:assembleLegacyDebug` and `:app:bundleLegacyRelease`), unit tests (`:app:testLegacyDebugUnitTest`), and verification runs.
- Treat `modern`, `legacyXr`, and `modernXr` as unmaintained in this fork. Do not add flavor-specific features, UI, resources, or routine maintenance to them.
- Edit `modern`, `legacyXr`, or `modernXr` only when a change to shared code (`app/src/main/`, `:ubuntufs`, `:iq80-leveldb`, `:snappy-java`, or shared Gradle or test configuration) breaks compilation or a shared contract in those flavors. Keep those fixes minimal.
- Keep the `modern`, `legacyXr`, and `modernXr` flavor definitions and source sets in place unless asked to remove them, so upstream merges stay manageable.

## Repository workflow

`adani` is the sole maintainer of this fork.

- The default branch is `master`.
- Do not open pull requests by default. This overrides the `Opening a PR` step in pstack playbooks.
- Commit completed, verified changes to `master` (or merge a local working branch into `master`) and push to `origin/master` unless the user asks for a PR.
