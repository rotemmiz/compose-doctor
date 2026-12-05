package dev.composedoctor.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ComposeDoctorPluginFunctionalTest {

    @TempDir
    lateinit var projectDir: File

    private val twoRules = sarifOf(
        """{ "ruleId": "RememberMissing", "level": "error",
             "message": { "text": "remember is missing" },
             "locations": [{ "physicalLocation": {
               "artifactLocation": { "uri": "A.kt" }, "region": { "startLine": 3 } } }] }""",
        """{ "ruleId": "ComposableNaming", "level": "warning",
             "message": { "text": "name should be PascalCase" },
             "locations": [{ "physicalLocation": {
               "artifactLocation": { "uri": "B.kt" }, "region": { "startLine": 5 } } }] }""",
    )

    private val oneRule = sarifOf(namingFinding(5))

    private fun namingFinding(line: Int, level: String = "warning") =
        """{ "ruleId": "ComposableNaming", "level": "$level",
             "message": { "text": "name should be PascalCase" },
             "locations": [{ "physicalLocation": {
               "artifactLocation": { "uri": "B.kt" }, "region": { "startLine": $line } } }] }"""

    private fun sarifOf(vararg results: String) = """
        { "version": "2.1.0", "runs": [ {
            "tool": { "driver": { "name": "detekt" } },
            "results": [ ${results.joinToString(",")} ] } ] }
    """.trimIndent()

    private fun writeProject(failBelow: Int? = null, sarif: String = twoRules, config: String = "") {
        File(projectDir, "findings.sarif").writeText(sarif)
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "fixture"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins { id("dev.composedoctor") }
            composeDoctor {
                autoConfigureDetekt.set(false)
                sarifReports.from("findings.sarif")
                ${failBelow?.let { "failBelow.set($it)" } ?: ""}
                $config
            }
            """.trimIndent(),
        )
    }

    private fun runner(vararg arguments: String) = GradleRunner.create()
        .withProjectDir(projectDir)
        .withPluginClasspath()
        .withArguments("composeDoctor", *arguments)

    private val reportJson get() = File(projectDir, "build/reports/compose-doctor/score.json")

    @Test
    fun `aggregates SARIF into the expected score and machine report`() {
        writeProject()
        val result = runner().build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":composeDoctor")?.outcome)
        // 1 error rule + 1 warning rule -> 100 - 1.5 - 0.75 = 97.75 -> 98
        assertTrue(result.output.contains("health score: 98/100"), result.output)
        assertTrue(result.output.contains("[GREAT]"))
        assertTrue(File(projectDir, ".compose-doctor/history.jsonl").exists())

        val json = reportJson.readText()
        assertTrue(reportJson.exists(), "expected score.json to be written")
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"status\": \"ok\""))
        assertTrue(json.contains("\"score\": 98"))
        assertFalse(json.contains("\"regression\""))
        assertTrue(json.contains("\"byRule\""))
        assertTrue(json.contains("\"RememberMissing\""))
        // error rule (1.5) ranks above the warning rule (0.75) in the plan
        assertTrue(
            json.indexOf("\"RememberMissing\"") < json.indexOf("\"ComposableNaming\""),
            "error rule should be ordered before warning rule in byRule",
        )
    }

    @Test
    fun `reports a delta against the previous run`() {
        writeProject(sarif = twoRules)
        runner().build() // first run: no previous state, no delta

        writeProject(sarif = oneRule) // fix RememberMissing
        val result = runner().build()

        // 98 -> 99 (one warning rule remains): +1, cleared 1, new 0
        assertTrue(result.output.contains("Δ vs previous run"), result.output)
        assertTrue(result.output.contains("cleared 1, new 0"), result.output)
        assertTrue(reportJson.readText().contains("\"fixedRules\""))
    }

    @Test
    fun `fails the build when the score is below the gate`() {
        writeProject(failBelow = 99)
        val result = runner().buildAndFail()

        assertTrue(result.output.contains("is below the required minimum of 99"), result.output)
        // the report is still written, with status reflecting the gate
        assertTrue(reportJson.readText().contains("\"status\": \"below_gate\""))
    }

    @Test
    fun `fails for a second occurrence of the same rule even when the score stays the same`() {
        val baseline = saveBaseline(oneRule)
        writeProject(sarif = sarifOf(namingFinding(2), namingFinding(5)))

        val result = runner("--baseline-report", baseline.absolutePath).buildAndFail()

        assertTrue(result.output.contains("found 1 new finding(s) since baseline"), result.output)
        assertTrue(result.output.contains("B.kt:2 [ComposableNaming]"), result.output)
        val report = reportJson.readText()
        assertTrue(report.contains("\"score\": 99"), report)
        assertTrue(report.contains("\"baselineScore\": 99"), report)
        assertTrue(report.contains("\"introducedFindings\""), report)
    }

    @Test
    fun `allows an existing finding to move and decrease in severity`() {
        val baseline = saveBaseline(sarifOf(namingFinding(5, level = "error")))
        writeProject(sarif = sarifOf(namingFinding(8)))

        val result = runner("--baseline-report", baseline.name).build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":composeDoctor")?.outcome)
        assertTrue(reportJson.readText().contains("\"introducedFindings\": []"))
    }

    @Test
    fun `rejects a baseline that uses a different ruleset`() {
        val baseline = saveBaseline(oneRule)
        baseline.writeText(baseline.readText().replace(ComposeDoctorPlugin.COMPOSE_RULES_VERSION, "0.0.0"))

        val result = runner("--baseline-report", baseline.name).buildAndFail()

        assertTrue(result.output.contains("must use the same schema and ruleset"), result.output)
    }

    @Test
    fun `requires an analysis report when comparing against a baseline`() {
        val baseline = saveBaseline(oneRule)
        check(File(projectDir, "findings.sarif").delete())

        val result = runner("--baseline-report", baseline.name).buildAndFail()

        assertTrue(result.output.contains("requires all configured SARIF reports"), result.output)
    }

    @Test
    fun `reads the configured detekt report and respects project severity overrides`() {
        File(projectDir, "settings.gradle.kts").writeText("""rootProject.name = "fixture"""")
        File(projectDir, "build.gradle.kts").writeText(
            """
            import dev.detekt.gradle.Detekt

            plugins { id("dev.composedoctor") }
            repositories { mavenCentral() }
            tasks.withType<Detekt>().configureEach {
                reports.sarif.outputLocation.set(layout.buildDirectory.file("custom/findings.sarif"))
            }
            """.trimIndent(),
        )
        val source = File(projectDir, "src/main/kotlin/Example.kt")
        source.parentFile.mkdirs()
        source.writeText("fun example() {}\n")

        runner().build()

        assertTrue(File(projectDir, "build/custom/findings.sarif").isFile)
        val findings = ScoreModel.readBaseline(reportJson).findings
        assertEquals("WARNING", findings.single { it.ruleId == "EmptyFunctionBlock" }.severity)

        val config = File(projectDir, "config/detekt/detekt.yml")
        config.parentFile.mkdirs()
        config.writeText("empty-blocks:\n  EmptyFunctionBlock:\n    severity: error\n")

        runner().build()

        val overriddenFindings = ScoreModel.readBaseline(reportJson).findings
        assertEquals("ERROR", overriddenFindings.single { it.ruleId == "EmptyFunctionBlock" }.severity)
    }

    @Test
    fun `counts opted-in Android Lint reports by their categories`() {
        writeProject(config = """
            detekt.set(dev.composedoctor.plugin.EngineLevel.OFF)
            androidLintReports.from("lint.sarif")
        """.trimIndent())
        File(projectDir, "lint.sarif").writeText(
            """
            { "version": "2.1.0", "runs": [ {
              "tool": { "driver": { "name": "Android Lint", "rules": [
                { "id": "CustomLabel", "defaultConfiguration": { "level": "warning" },
                  "properties": { "tags": ["Accessibility", "Usability"] } },
                { "id": "CustomIntentCheck", "defaultConfiguration": { "level": "warning" },
                  "properties": { "tags": ["Security"] } }
              ] } },
              "results": [
                { "ruleId": "CustomLabel", "message": { "text": "Missing label" } },
                { "ruleId": "CustomIntentCheck", "level": "error", "message": { "text": "Unsafe intent" } },
                { "ruleId": "IgnoredNote", "level": "note", "message": { "text": "Informational" } }
              ]
            } ] }
            """.trimIndent(),
        )

        runner().build()

        val report = Json.parseToJsonElement(reportJson.readText()).jsonObject
        val dimensions = report.getValue("dimensions").jsonObject
        assertEquals(2, report.getValue("totalFindings").jsonPrimitive.int)
        assertEquals(1, report.getValue("uniqueErrorRules").jsonPrimitive.int)
        assertEquals(1, report.getValue("uniqueWarningRules").jsonPrimitive.int)
        assertEquals(99, dimensions.getValue("ACCESSIBILITY").jsonPrimitive.int)
        assertEquals(99, dimensions.getValue("SECURITY").jsonPrimitive.int)
    }

    private fun saveBaseline(sarif: String): File {
        writeProject(sarif = sarif)
        runner().build()
        return reportJson.copyTo(File(projectDir, "baseline.json"))
    }
}
