---
name: compose-doctor
description: Use when writing, reviewing, or fixing Android Jetpack Compose code (@Composable functions, Modifier usage, state/remember, ViewModels). Runs the compose-doctor Gradle task to get a 0-100 health score and SARIF findings, then fixes them iteratively. Trigger on requests like "check my Compose code", "improve this composable", "why is this recomposing", or after generating Compose UI.
---

# compose-doctor

A deterministic health check for Jetpack Compose. It runs detekt + the
`io.nlopez.compose.rules` ruleset, then scores the result 0–100. Use it both to **diagnose** an
existing codebase and to **verify** Compose you just wrote.

## The fix loop

0. **Find or bootstrap the task.** Check whether the `composeDoctor` task exists:
   ```bash
   ./gradlew tasks --all 2>/dev/null | grep -q composeDoctor && echo applied || echo missing
   ```
   - **applied** → just run it (step 1). The plugin is on the build (or wired via a composite build).
   - **missing** → bootstrap it without editing any build file, using the bundled init script:
     ```bash
     ./gradlew --init-script "${CLAUDE_PLUGIN_ROOT:-.}/init/compose-doctor.init.gradle.kts" composeDoctor
     ```
     This resolves the plugin (`dev.composedoctor`) from the Gradle Plugin Portal. If resolution
     fails, fall back to applying the plugin to the target module's `build.gradle.kts`
     (`plugins { id("dev.composedoctor") version "0.3.0" }`, or a composite `includeBuild` of a
     compose-doctor checkout — see the project README) and re-run.

1. **Run it.**
   ```bash
   ./gradlew composeDoctor          # whole project
   ./gradlew :feature:home:composeDoctor   # a single module, if applied there
   ```
2. **Read the machine-readable report**, not the console:
   - `build/reports/compose-doctor/score.json` — `score`, `status` (`ok`/`below_gate`),
     per-`dimension` sub-scores, a **`byRule`** remediation plan, a **`delta`** vs the previous
     run, and the `findings` array (each with a stable `id`).
   - `build/reports/detekt/detekt.sarif` — same findings in SARIF, with precise locations.
3. **Take `byRule[0]`.** It is pre-sorted by score-per-fix and carries `scoreImpactIfCleared`,
   `fixHint`, and `docsUrl`. The score counts *unique rule IDs*, not instances
   (`score = 100 − uniqueErrorRules×1.5 − uniqueWarningRules×0.75`), so **fix every instance of
   that one rule** — partial fixes score nothing.
4. **Re-run and verify**: check `delta.fixedRules` contains the rule you targeted, the score went
   up, and `delta.newRules` is empty (you didn't introduce anything). Then **also run
   `:module:compileKotlin` / tests** — a Compose fix that changes a signature can break call sites;
   a higher score with a broken build is a regression, so revert if so.
5. Repeat until the score is satisfactory (75+ is "Great") or the remaining rules need human
   judgement.

**Integrity:** fix, don't suppress. Do **not** add `@Suppress`, edit the baseline, or disable rules
in `detekt.yml` to raise the score unless the user explicitly approved it — and if so, leave a
justification comment at the suppression site. Gaming the score is a failure.

## Writing good Compose in the first place

Avoid these — they are exactly what the tool flags:

- **Composable naming:** UI-emitting `@Composable` functions return `Unit` and are **PascalCase**
  (`ProfileCard`, not `profileCard`). (`ComposableNaming`)
- **Modifier parameter:** any composable that emits UI should accept `modifier: Modifier =
  Modifier`, placed after required params and before other optionals, with a default.
  (`ModifierMissing`, `ModifierWithoutDefault`, `ComposableParamOrder`)
- **Remember your state:** never call `mutableStateOf(...)` directly in a composable body —
  wrap it: `var x by remember { mutableStateOf(...) }`. (`RememberMissing`)
- **Don't pass `MutableState` as a parameter.** Hoist state: pass the value down and an
  `onXChange: (T) -> Unit` lambda up. (`MutableStateParam`)
- **Don't forward ViewModels** through multiple composables. Pass the concrete state and
  callbacks the child needs, not the whole ViewModel. (`ViewModelForwarding`, `ViewModelInjection`)
- **Stable parameters:** prefer `ImmutableList`/`PersistentList` over `List` for params that drive
  recomposition. (`UnstableCollections`)

For performance fixes, consult the [Android Compose performance skill](https://github.com/android/skills/blob/main/jetpack-compose/jetpack-compose-performance/SKILL.md)
and check the project's Compose Runtime version. For example, Android recommends `computedStateOf`
for lightweight derived values starting in Compose Runtime 1.13. When Android CLI is available,
use `android preview render` to verify changes to a screen with a Compose preview.

## Gating

To block a build below a threshold, configure the plugin:
```kotlin
composeDoctor { failBelow.set(75) }
```
Or in CI, use the reusable workflow at `.github/workflows/compose-doctor.yml` (uploads SARIF for
inline annotations and posts the score on the PR).

## Notes

- Findings come from compose-rules via detekt (PSI based) — they apply even when a module is not
  fully type-resolved. A few rules are skipped without type resolution; running through the Gradle
  plugin (which has the compiled classpath) gives the most complete results.
- compose-doctor does not auto-rewrite code: it gives you precise, structured findings; **you**
  apply the fix and re-run to confirm.
