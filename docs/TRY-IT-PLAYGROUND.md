# Try Compose Doctor on the playground

The playground runs v1 from source on a small Kotlin project with intentional findings.
Use JDK 21. The playground uses plain detekt and runs without the Android SDK.

## Run and inspect

```bash
./gradlew -p playground composeDoctor
jq '.byRule[0]' playground/build/reports/compose-doctor/score.json
```

The initial score is **74/100** with 32 findings across 26 rules. The score report lists the
rules in suggested fix order. Exact locations are in `playground/build/reports/detekt/detekt.sarif`.
See the [report format](AGENT-HARNESS.md) and [rule policy](RULES.md).

## Fix a finding

In `playground/src/main/kotlin/dev/composedoctor/playground/ui/state/Editors.kt`, wrap the
`mutableStateOf(false)` call in `Toggle()` with `remember { … }` to fix `RememberMissing`.
Run `./gradlew -p playground composeDoctor` again. The score rises to **75/100** and
`delta.fixedRules` includes `RememberMissing`.

## Try a score gate

Add this to `playground/build.gradle.kts` and run the task again.

```kotlin
composeDoctor { failBelow.set(80) }
```

Gradle fails and the score report records `"status": "below_gate"`. Remove the setting when
you finish. To try the same loop with a coding agent, see the [skill install guide](../skills/README.md).
