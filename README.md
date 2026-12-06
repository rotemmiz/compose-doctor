# Compose Doctor

[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/dev.composedoctor?color=0ea5a4&logo=gradle)](https://plugins.gradle.org/plugin/dev.composedoctor)
[![CI](https://github.com/rotemmiz/compose-doctor/actions/workflows/ci.yml/badge.svg)](https://github.com/rotemmiz/compose-doctor/actions/workflows/ci.yml)
[![Website](https://img.shields.io/badge/web-composedoctor.dev-0ea5a4)](https://composedoctor.dev)

Compose Doctor checks Jetpack Compose and Kotlin with detekt and Compose Rules. It produces a
0–100 health score, a fix list, and SARIF for code scanning.

## Use it in your project

Add the published plugin to a module's `build.gradle.kts`.
[Gradle Plugin Portal](https://plugins.gradle.org/plugin/dev.composedoctor)

```kotlin
plugins {
    id("dev.composedoctor") version "1.0.0"
}
```

Run `./gradlew :app:composeDoctor`. The score and findings go to
`app/build/reports/compose-doctor/score.json`. Use `composeDoctor { failBelow.set(75) }` to set a
minimum score. See the [rule policy](docs/RULES.md) for configuration.

## Upgrading to v1

v1 uses detekt `2.0.0-alpha.7` and Compose Rules `0.6.10`.

- **Requirements.** Use JDK 17+, Gradle 8.14+, and AGP 8.8.2+ for Android. If you apply detekt
  directly, switch to `dev.detekt` and migrate your config, baselines, and custom rules.
  [detekt 2 migration guide](https://detekt.dev/changelog-2.0.0/)
- **Scan coverage.** v1 uses type resolution for Android debug and Kotlin JVM main sources.
  Set `composeDoctor { detektTaskName.set("detektDemoDebug") }` to select another task. If neither
  default task exists, Compose Doctor uses plain `detekt` without type resolution.
- **CI paths and baselines.** Point the `sarif` input at the selected task's output under
  `build/reports/detekt/`. The defaults are `debug.sarif` for Android, `main.sarif` for Kotlin JVM,
  and `detekt.sarif` for plain detekt. Regenerate score baselines with the same versions, config,
  and task as the PR scan.
- **Report validation.** Missing or invalid SARIF fails the scan. A complete report with zero
  findings is valid. A module produces no score if it has neither detekt sources nor additional reports.
- **GitHub Enterprise Server.** Check support for Node.js 24 and CodeQL Action v4 before
  upgrading. [CodeQL support](https://github.blog/changelog/2025-10-28-upcoming-deprecation-of-codeql-action-v3/)

## Try v1 from source

From a v1 checkout, run the playground with JDK 21. It scores 74/100 with 32 findings.

```bash
./gradlew -p playground composeDoctor
```

To try v1 in your project, add `includeBuild("../compose-doctor")` inside `pluginManagement`
in `settings.gradle.kts` and apply `id("dev.composedoctor")` without a version. Make
`gradlePluginPortal()`, `mavenCentral()`, and `google()` available to the build.
[Playground walkthrough](docs/TRY-IT-PLAYGROUND.md)

## CI

The reusable workflow posts a PR score and uploads SARIF to GitHub code scanning. This example
uses v1's Android debug task.

```yaml
name: Compose health
on: pull_request

permissions:
  contents: read
  pull-requests: write
  security-events: write

jobs:
  health:
    uses: rotemmiz/compose-doctor/.github/workflows/compose-doctor.yml@v1.0.0
    with:
      gradle-args: ":app:composeDoctor"
      report-json: app/build/reports/compose-doctor/score.json
      sarif: app/build/reports/detekt/debug.sarif
      fail-below: 75
```

For plain detekt, use `app/build/reports/detekt/detekt.sarif`. Set `fail-on-new-findings: true`
to compare a PR with its base using matching analyzers and config.
To compare with a saved score locally, run `./gradlew :app:composeDoctor --baseline-report base-score.json`.

## The score

Each distinct error rule subtracts 1.5 points and each distinct warning rule subtracts 0.75.
Clear every occurrence of a rule to recover its points. **75+ Great · 50–74 Needs work · Below 50 Critical.**

## Include Android Lint findings

With AGP 9.3.3+, attach the variant's Lint SARIF artifact.

```kotlin
import com.android.build.api.artifact.SingleArtifact

androidComponents.onVariants(androidComponents.selector().withName("debug")) { variant ->
    composeDoctor.androidLintReports.from(variant.artifacts.get(SingleArtifact.LINT_SARIF_REPORT))
}
```

On earlier AGP versions, enable `android.lint.sarifReport` and pass the output file to
`androidLintReports`. Run Lint before scoring or add it as a task dependency.

## Agent skill

The skill reads the fix list, clears one rule at a time, and verifies each change.
See the [install guide](skills/README.md) and [report format](docs/AGENT-HARNESS.md).

[MIT License](LICENSE)
