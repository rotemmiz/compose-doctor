package dev.composedoctor.plugin

import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers the `composeDoctor` task and, by default, wires up detekt + compose-rules so the
 * task has something to score.
 *
 * Pipeline: detekt (with the `io.nlopez.compose.rules` ruleset) emits SARIF -> [ComposeDoctorTask]
 * aggregates every SARIF report -> normalized findings -> 0-100 health score.
 *
 * Set `composeDoctor { autoConfigureDetekt.set(false) }` to manage detekt yourself and only
 * aggregate the reports you point at via `sarifReports`.
 */
class ComposeDoctorPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        val ext = target.extensions.create("composeDoctor", ComposeDoctorExtension::class.java)
        ext.autoConfigureDetekt.convention(true)
        ext.detekt.convention(EngineLevel.ERRORS_AND_WARNINGS)
        ext.compose.convention(EngineLevel.ERRORS_AND_WARNINGS)
        ext.reportJson.convention(
            target.layout.buildDirectory.file("reports/compose-doctor/score.json"),
        )
        ext.stateFile.convention(
            target.layout.projectDirectory.file(".compose-doctor/last-run.json"),
        )
        ext.historyFile.convention(
            target.layout.projectDirectory.file(".compose-doctor/history.jsonl"),
        )

        val task = target.tasks.register("composeDoctor", ComposeDoctorTask::class.java) { t ->
            t.group = "verification"
            t.description = "Aggregates SARIF reports into a Compose health score."
            t.sarifReports.from(ext.sarifReports)
            t.androidLintReports.from(ext.androidLintReports)
            t.failBelow.set(ext.failBelow)
            t.reportJson.set(ext.reportJson)
            t.stateFile.set(ext.stateFile)
            t.historyFile.set(ext.historyFile)
            t.rulesetVersion.set("compose-rules $COMPOSE_RULES_VERSION · detekt $DETEKT_VERSION")
            t.projectDir.set(target.layout.projectDirectory)
            t.detektLevel.set(ext.detekt)
            t.composeLevel.set(ext.compose)
        }

        target.afterEvaluate {
            if (ext.autoConfigureDetekt.get()) {
                configureDetekt(target, task)
            }
        }
    }

    private fun configureDetekt(
        target: Project,
        composeDoctor: org.gradle.api.tasks.TaskProvider<ComposeDoctorTask>,
    ) {
        target.pluginManager.apply("dev.detekt")
        target.dependencies.add(
            "detektPlugins",
            "io.nlopez.compose.rules:detekt:$COMPOSE_RULES_VERSION",
        )

        val ext = target.extensions.getByType(ComposeDoctorExtension::class.java)
        target.extensions.configure(DetektExtension::class.java) { d ->
            d.buildUponDefaultConfig.set(true)
            // Respect the project's own detekt config (config/detekt/detekt.yml, anything set on the
            // detekt {} extension, or composeDoctor.configFile) and layer our bundled policy UNDER
            // it — detekt merges later files over earlier, so the project's config wins.
            val projectConfigs = (d.config.files.toList() + nativeDetektConfigs(target)).distinct()
            d.config.setFrom(
                DetektConfig.materialize(
                    target,
                    applyDetektSeverities = ext.detekt.get().appliesSeverityOverlay,
                    applyComposeSeverities = ext.compose.get().appliesSeverityOverlay,
                ),
            )
            projectConfigs.forEach { d.config.from(it) }
        }

        val detektTasks = target.tasks.withType(Detekt::class.java)
        detektTasks.configureEach { t ->
            t.reports.sarif.required.set(true)
            // Report findings instead of failing the analysis task, so we can score them.
            t.ignoreFailures.set(true)
        }

        val defaultReport = target.layout.buildDirectory.file("reports/detekt/detekt.sarif")
        val mainDetekt = target.tasks.named("detekt", Detekt::class.java)
        val hasSources = mainDetekt.map { !it.source.isEmpty }
        val mainReport = mainDetekt.map { (it.reports.sarif.outputLocation.orNull ?: defaultReport.get()).asFile }
        composeDoctor.configure { t ->
            t.dependsOn(detektTasks)
            t.detektHasSources.set(hasSources)
            t.sarifReports.from(hasSources.zip(mainReport) { hasInput, report ->
                if (hasInput) listOf(report) else emptyList()
            })
        }
    }

    /** detekt's own config files to honour: its conventional path plus an explicit override. */
    private fun nativeDetektConfigs(target: Project): List<java.io.File> = buildList {
        target.layout.projectDirectory.file("config/detekt/detekt.yml").asFile
            .takeIf { it.exists() }?.let(::add)
        target.extensions.getByType(ComposeDoctorExtension::class.java)
            .configFile.orNull?.asFile?.let(::add)
    }

    companion object {
        const val COMPOSE_RULES_VERSION = "0.6.10"
        const val DETEKT_VERSION = "2.0.0-alpha.7"
    }
}
