package dev.composedoctor.plugin

import dev.composedoctor.rulemap.RuleMap
import dev.composedoctor.scoring.Dimension
import dev.composedoctor.scoring.Finding
import dev.composedoctor.scoring.Severity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.gradle.api.GradleException
import java.io.File
import java.io.IOException

/**
 * Minimal SARIF 2.1.0 reader: extracts ruleId, severity, location, and message from each
 * result. Engine-agnostic, so it works for detekt, android-lint, or anything else emitting
 * SARIF. A score requires a complete run. Rule metadata provides default severity when needed.
 */
object SarifReader {
    fun read(file: File): List<Finding> = read(file, androidLint = false)

    internal fun readAndroidLint(file: File): List<Finding> = read(file, androidLint = true)

    private fun read(file: File, androidLint: Boolean): List<Finding> {
        if (!file.isFile) throw GradleException("Missing SARIF report: $file")
        return try {
            parse(Json.parseToJsonElement(file.readText()).jsonObject, androidLint)
        } catch (failure: IOException) {
            throw GradleException("Could not read SARIF report: $file", failure)
        } catch (failure: IllegalArgumentException) {
            throw GradleException("Invalid SARIF report $file: ${failure.message}", failure)
        }
    }

    private fun parse(root: JsonObject, androidLint: Boolean): List<Finding> {
        require(root.string("version") == "2.1.0") { "Expected SARIF version 2.1.0" }
        val runs = root["runs"]?.jsonArray.orEmpty()
        require(runs.isNotEmpty()) { "Expected at least one analysis run" }
        return runs.flatMap { runEl ->
            val run = runEl.jsonObject
            val driver = run["tool"]?.jsonObject?.get("driver")?.jsonObject
            val engine = requireNotNull(driver?.string("name")?.takeIf { it.isNotBlank() }) {
                "Expected a tool driver name"
            }
            require(!androidLint || engine == "Android Lint") { "Expected an Android Lint SARIF run" }
            for (invocation in run["invocations"]?.jsonArray.orEmpty()) {
                val successful = invocation.jsonObject["executionSuccessful"]?.jsonPrimitive
                require(successful != null && !successful.isString && successful.booleanOrNull == true) {
                    "$engine did not complete an analysis invocation successfully"
                }
            }
            val results = requireNotNull(run["results"]?.jsonArray) { "Expected an explicit results array" }
            val rules = readRules(driver, androidLint)
            results.mapNotNull { parseResult(it.jsonObject, engine, rules) }
        }
    }

    private data class SarifRule(val dimension: Dimension?, val defaultLevel: String?)

    private fun readRules(driver: JsonObject?, androidLint: Boolean): Map<String, SarifRule> = buildMap {
        for (entry in driver?.get("rules")?.jsonArray.orEmpty()) {
            val rule = entry.jsonObject
            val id = requireNotNull(rule.string("id")?.takeIf { it.isNotBlank() }) { "Expected a rule ID" }
            val dimension = if (androidLint) lintDimension(rule) else null
            val defaultLevel = rule["defaultConfiguration"]?.jsonObject?.string("level")
            put(id, SarifRule(dimension, defaultLevel))
        }
    }

    private fun lintDimension(rule: JsonObject): Dimension? {
        val tags = rule["properties"]?.jsonObject?.get("tags")?.jsonArray.orEmpty()
        return tags.firstNotNullOfOrNull { tag ->
            when (tag.jsonPrimitive.contentOrNull) {
                "Accessibility" -> Dimension.ACCESSIBILITY
                "Security" -> Dimension.SECURITY
                "Performance" -> Dimension.PERFORMANCE
                "Correctness" -> Dimension.STATE_CORRECTNESS
                else -> null
            }
        }
    }

    private fun parseResult(result: JsonObject, engine: String, rules: Map<String, SarifRule>): Finding? {
        val description = requireNotNull(result["message"]?.jsonObject) { "Expected a result message" }
        when (val kind = result.string("kind") ?: "fail") {
            "pass", "notApplicable", "informational", "open", "review" -> return null
            "fail" -> Unit
            else -> throw IllegalArgumentException("Unknown result kind '$kind'")
        }
        // SARIF rule IDs are namespaced, e.g. "detekt.potential-bugs.UnsafeCast". The RuleMap and
        // the report key on the bare rule name; the rule set drives the dimension fallback.
        val fullRuleId = result.string("ruleId") ?: result["rule"]?.jsonObject?.string("id")
        require(!fullRuleId.isNullOrBlank()) { "Expected a rule identifier for a finding" }
        val parts = fullRuleId.split('.')
        val ruleId = parts.last()
        val ruleSet = parts.getOrNull(parts.size - 2)
        val rule = rules[fullRuleId]
        val level = result.string("level") ?: rule?.defaultLevel ?: "warning"
        val severity = when (level) {
            "error" -> Severity.ERROR
            "warning" -> Severity.WARNING
            "note", "none" -> Severity.INFO
            else -> throw IllegalArgumentException("Unknown SARIF severity '$level'")
        }
        val message = description.string("text") ?: description.string("markdown") ?: description.string("id").orEmpty()
        val physical = result["locations"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("physicalLocation")?.jsonObject
        val uri = physical?.get("artifactLocation")?.jsonObject
            ?.get("uri")?.jsonPrimitive?.contentOrNull.orEmpty()
        val line = physical?.get("region")?.jsonObject
            ?.get("startLine")?.jsonPrimitive?.intOrNull ?: 0

        return Finding(
            ruleId = ruleId,
            dimension = rule?.dimension ?: RuleMap.dimensionFor(ruleId, ruleSet),
            severity = severity,
            filePath = uri,
            line = line,
            message = message,
            engine = engine,
            ruleSet = ruleSet,
        )
    }

    private fun JsonObject.string(key: String): String? = get(key)?.jsonPrimitive?.let { value ->
        require(value.isString) { "Expected '$key' to be a string" }
        value.content
    }
}
