# Try compose-doctor on the playground

A hands-on tour. The repo ships `playground/` — a deliberately-flawed mini "feed app" wired to the
plugin from source — so you can see the score, the machine report, and the fix loop without setting
up your own project.

## Prerequisites

- JDK 21 (`java -version` → 21). The Gradle wrapper handles the rest.
- No Android SDK needed — the playground is *analysed* (detekt PSI), not compiled.

## 1. Run it

From the repo root:

```bash
./gradlew -p playground composeDoctor
```

Expected:

```
compose-doctor — health score: 74/100  [NEEDS_WORK]
  unique error rules:   9
  unique warning rules: 17
  total findings:       32

  by dimension:
    ACCESSIBILITY      100/100
    ARCHITECTURE       84/100
    PERFORMANCE        96/100
    SECURITY           100/100
    STATE_CORRECTNESS  94/100
```

> Score = `100 − errorRules×1.5 − warningRules×0.75` → `100 − 9×1.5 − 17×0.75 = 73.75 → 74`.
> State bugs such as `RememberMissing` count as **errors** (−1.5). Design and naming issues count as
> **warnings** (−0.75). The playground leaves Android Lint off, so Security and Accessibility each
> score 100. See [RULES.md](RULES.md) for the policy.

## 2. Read the machine report

```bash
jq '.byRule[0]' playground/build/reports/compose-doctor/score.json     # top of the fix plan
cat playground/build/reports/detekt/detekt.sarif                        # SARIF, exact locations
```

The first `byRule` entry (highest score-per-fix first):

```json
{
  "ruleId": "CompositionLocalAllowlist",
  "severity": "ERROR",
  "dimension": "ARCHITECTURE",
  "count": 1,
  "scoreImpactIfCleared": 1.5,
  "autoFixable": false,
  "docsUrl": null,
  "fixHint": "Avoid this CompositionLocal or add it to the allowlist."
}
```

See [AGENT-HARNESS.md](AGENT-HARNESS.md) for the full schema.

## 3. What's wrong, and where

**Compose Rules** and **detekt** report 26 unique rules across 32 findings. Under
compose-doctor's curated policy ([RULES.md](RULES.md)) the pure-style detekt rules (MagicNumber,
WildcardImport, naming, …) are disabled, so what remains is Compose health + real bugs. By file:

| File | Error tier (−1.5) | Warning tier (−0.75) |
|---|---|---|
| `ui/FeedScreen.kt` | ViewModelInjection, LambdaParameterInRestartableEffect | ComposableNaming, ModifierMissing, UnstableCollections, MutableParams, LambdaParameterEventTrailing |
| `ui/components/Cards.kt` | MultipleEmitters, ContentEmitterReturningValues | ModifierNaming, ModifierWithoutDefault, ComposableParamOrder, ModifierReused, ModifierNotUsedAtRoot |
| `ui/state/Editors.kt` | MutableStateParam, RememberMissing, MutableStateAutoboxing | — |
| `ui/theme/Locals.kt` | CompositionLocalAllowlist | CompositionLocalNaming |
| `ui/Previews.kt` | — | PreviewPublic |
| `data/FeedRepository.kt` | SwallowedException | TooGenericExceptionCaught, TooGenericExceptionThrown, ThrowingExceptionsWithoutMessageOrCause, ComplexCondition, EmptyFunctionBlock |

Each composable is annotated with the rule it is meant to trip (search for `// ISSUE`).

> Two things are intentionally *not* flagged: `ui/Material2Screen.kt` uses Material 2, but the
> `Material2` rule is **off by default** (using M2 is a migration choice, not a defect — see
> [RULES.md](RULES.md)); and rules that need **type resolution** (`ViewModelForwarding`,
> `ModifierComposed`, `ModifierClickableOrder`) are skipped because the playground is analysed
> PSI-only. A real module that compiles surfaces those too.

## 4. Watch the score move (the fix loop)

The score moves only when the **last** instance of a rule is gone. Pick a single-instance rule —
e.g. fix `RememberMissing` in `ui/state/Editors.kt`:

```kotlin
// Toggle(): wrap the state in remember
val checked = remember { mutableStateOf(false) }
```

```bash
./gradlew -p playground composeDoctor
```

Expected:

```
compose-doctor — health score: 75/100  [GREAT]
  unique error rules:   8
  Δ vs previous run:        +1  (cleared 1, new 0)
```

Clearing `RememberMissing` adds 1.5 before rounding. The displayed score rises from **74 to 75**.
`score.json` records the change:

```json
"delta": { "vs": "previous run", "score": 1, "newRules": [], "fixedRules": ["RememberMissing"] }
```

Try a rule with multiple instances (e.g. `ComposableNaming`, which fires twice): fixing only one
occurrence leaves the rule — and the score — unchanged until you clear them all.

## 5. Try the gate

```kotlin
// playground/build.gradle.kts
composeDoctor { failBelow.set(80) }
```

`./gradlew -p playground composeDoctor` now exits non-zero and `score.json` shows
`"status": "below_gate"`. Fix findings until the score clears the bar.

## 6. Try the agent loop

```text
/plugin marketplace add rotemmiz/compose-doctor   # then: /plugin install compose-doctor@compose-doctor
```
(or, without the marketplace: `cp -r skills/compose-doctor .claude/skills/compose-doctor`)

Using a different agent? Codex, OpenCode, Antigravity, and Cursor auto-read the root
[`AGENTS.md`](../AGENTS.md) (zero install); Gemini CLI installs it as an extension
(`gemini extensions install https://github.com/rotemmiz/compose-doctor`). Full matrix in
[`skills/README.md`](../skills/README.md).

Prompt: *"Run compose-doctor on the playground and raise the score by fixing the findings, one
rule at a time. Verify the build still compiles, and don't suppress anything."* The agent should
read `score.json`'s `byRule`, clear the highest-value rule, re-run, and watch the delta — the loop
in [AGENT-HARNESS.md](AGENT-HARNESS.md).

## 7. Reset

```bash
git checkout -- playground/                # undo any edits
rm -rf playground/.compose-doctor          # clear last-run.json / history.jsonl
```
