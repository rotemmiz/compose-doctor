package dev.composedoctor.plugin

import dev.composedoctor.rulemap.RuleMap
import dev.composedoctor.scoring.Dimension
import dev.composedoctor.scoring.Finding
import dev.composedoctor.scoring.Severity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Minimal SARIF 2.1.0 reader: extracts ruleId, severity, location, and message from each
 * result. Engine-agnostic, so it works for detekt, android-lint, or anything else emitting
 * SARIF. Severity maps from the SARIF `level` field; the dimension is resolved via [RuleMap].
 */
object SarifReader {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun read(file: File): List<Finding> = read(file, androidLint = false)

    internal fun readAndroidLint(file: File): List<Finding> = read(file, androidLint = true)

    private fun read(file: File, androidLint: Boolean): List<Finding> {
        require(file.isFile) { "Missing SARIF report: $file" }
        val root = json.parseToJsonElement(file.readText()).jsonObject
        val runs = root["runs"]?.jsonArray.orEmpty()
        require(!androidLint || runs.isNotEmpty()) { "Android Lint SARIF contains no runs: $file" }
        return runs.flatMap { runEl ->
            val run = runEl.jsonObject
            val driver = run["tool"]?.jsonObject?.get("driver")?.jsonObject
            val engine = driver?.get("name")?.jsonPrimitive?.contentOrNull ?: "unknown"
            val results = run["results"]?.jsonArray
            require(!androidLint || (engine == "Android Lint" && results != null)) {
                "Expected an Android Lint SARIF run with results: $file"
            }
            val rules = if (androidLint || engine == "detekt") readRules(driver, androidLint) else emptyMap()
            results.orEmpty().mapNotNull { parseResult(it.jsonObject, engine, rules) }
        }
    }

    private data class SarifRule(val dimension: Dimension?, val defaultLevel: String?)

    private fun readRules(driver: JsonObject?, androidLint: Boolean): Map<String, SarifRule> = buildMap {
        for (entry in driver?.get("rules")?.jsonArray.orEmpty()) {
            val rule = entry.jsonObject
            val id = rule["id"]?.jsonPrimitive?.contentOrNull ?: continue
            val dimension = if (androidLint) lintDimension(rule) else null
            val defaultLevel = rule["defaultConfiguration"]?.jsonObject?.get("level")?.jsonPrimitive?.contentOrNull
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
        // SARIF rule IDs are namespaced, e.g. "detekt.potential-bugs.UnsafeCast". The RuleMap and
        // the report key on the bare rule name; the rule set drives the dimension fallback.
        val fullRuleId = result["ruleId"]?.jsonPrimitive?.contentOrNull ?: return null
        val parts = fullRuleId.split('.')
        val ruleId = parts.last()
        val ruleSet = parts.getOrNull(parts.size - 2)
        val rule = rules[fullRuleId]
        val level = result["level"]?.jsonPrimitive?.contentOrNull ?: rule?.defaultLevel
        val severity = when (level) {
            "error" -> Severity.ERROR
            "warning" -> Severity.WARNING
            else -> Severity.INFO
        }
        val message = result["message"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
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
}
