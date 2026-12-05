package dev.composedoctor.plugin

import dev.composedoctor.scoring.Severity
import kotlinx.serialization.Serializable
import org.gradle.api.GradleException

@Serializable
internal data class RegressionReport(val baselineScore: Int, val introducedFindings: List<FindingJson>) {
    companion object {
        fun compare(baseline: ScoreJson, current: ScoreJson): RegressionReport {
            if (baseline.schemaVersion != current.schemaVersion || baseline.rulesetVersion != current.rulesetVersion) {
                throw GradleException(
                    "compose-doctor baseline and current reports must use the same schema and ruleset. " +
                        "Regenerate the baseline with ${current.rulesetVersion}.",
                )
            }
            val previousByKey = baseline.findings.groupBy(::key)
            val introduced = current.findings.groupBy(::key).flatMap { (identity, findings) ->
                unmatched(previousByKey[identity].orEmpty(), findings)
            }.sortedWith(compareBy({ it.file }, { it.line }, { it.ruleId }))
            return RegressionReport(baseline.score, introduced)
        }

        private fun unmatched(previous: List<FindingJson>, current: List<FindingJson>): List<FindingJson> {
            val available = previous.sortedByDescending { Severity.valueOf(it.severity) }.toMutableList()
            return buildList {
                for (severity in Severity.entries) {
                    val eligible = available.filter { Severity.valueOf(it.severity) <= severity }.toMutableList()
                    val unmatchedLines = current.filter { it.severity == severity.name }.filter { finding ->
                        val match = eligible.firstOrNull { it.line == finding.line } ?: return@filter true
                        eligible.remove(match)
                        available.remove(match)
                        false
                    }
                    unmatchedLines.forEach { finding ->
                        // An existing finding can move when lines are added or removed.
                        val match = eligible.removeFirstOrNull()
                        if (match == null) add(finding) else available.remove(match)
                    }
                }
            }
        }

        private fun key(finding: FindingJson) = Key(finding.engine, finding.ruleId, finding.file, finding.message)

        private data class Key(val engine: String, val rule: String, val file: String, val message: String)
    }
}
