package dev.composedoctor.plugin

import dev.composedoctor.scoring.Scorer
import dev.composedoctor.scoring.Severity
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files

/** Aggregates SARIF reports into a single Compose health score and machine-readable report. */
@DisableCachingByDefault(because = "The report depends on the previous run and appends local history.")
abstract class ComposeDoctorTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sarifReports: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val androidLintReports: ConfigurableFileCollection

    // Gradle's file snapshots omit missing paths. Track the requested inputs as well.
    @get:Input
    internal val expectedReportPaths: List<String>
        get() = (sarifReports.files + androidLintReports.files).map { it.absolutePath }.sorted()

    @get:Input
    @get:Optional
    internal abstract val detektHasSources: Property<Boolean>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val baselineReport: RegularFileProperty

    @Option(option = "baseline-report", description = "Fail if findings are introduced since this score.json.")
    fun baselineReport(path: String) {
        baselineReport.set(projectDir.get().asFile.resolve(path))
    }

    @get:Input
    @get:Optional
    abstract val failBelow: Property<Int>

    @get:Input
    abstract val rulesetVersion: Property<String>

    @get:Input
    abstract val detektLevel: Property<EngineLevel>

    @get:Input
    abstract val composeLevel: Property<EngineLevel>

    @get:Internal
    abstract val projectDir: DirectoryProperty

    @get:OutputFile
    @get:Optional
    abstract val reportJson: RegularFileProperty

    @get:OutputFile
    @get:Optional
    abstract val stateFile: RegularFileProperty

    @get:OutputFile
    @get:Optional
    abstract val historyFile: RegularFileProperty

    @TaskAction
    fun run() {
        val lintReports = androidLintReports.files
        val reports = sarifReports.files - lintReports
        val hasReports = reports.isNotEmpty() || lintReports.isNotEmpty()
        val baseline = if (hasReports) baselineReport.orNull?.asFile?.let(ScoreModel::readBaseline) else null
        val output = reportJson.orNull?.asFile
        output?.let { Files.deleteIfExists(it.toPath()) }
        if (!hasReports) {
            if (detektHasSources.orNull == false) {
                logger.lifecycle("compose-doctor: skipping $path because detekt has no sources")
                return
            }
            throw GradleException("compose-doctor has no SARIF reports configured for $path")
        }
        val findings = EngineFilter.keep(
            reports.flatMap(SarifReader::read),
            detekt = detektLevel.getOrElse(EngineLevel.ERRORS_AND_WARNINGS),
            compose = composeLevel.getOrElse(EngineLevel.ERRORS_AND_WARNINGS),
        ) + lintReports.flatMap(SarifReader::readAndroidLint).filter { it.severity != Severity.INFO }

        val score = Scorer.score(findings)
        val gate = failBelow.orNull
        val belowGate = gate != null && score.overall < gate
        val status = if (belowGate) "below_gate" else "ok"

        val previous = stateFile.orNull?.asFile?.let { RunStateStore.read(it) }
        val dto = ScoreModel.build(
            score = score,
            findings = findings,
            rulesetVersion = rulesetVersion.getOrElse("unknown"),
            status = status,
            previous = previous,
            projectDir = projectDir.get().asFile,
        )
        val regression = baseline?.let { RegressionReport.compare(it, dto) }

        logger.lifecycle(ScoreReport.render(dto))

        if (output != null) {
            output.parentFile?.mkdirs()
            output.writeText(ScoreModel.toJsonString(dto, regression))
        }
        stateFile.orNull?.asFile?.let { f ->
            RunStateStore.write(f, RunState(score.overall, dto.byRule.map { it.ruleId }))
        }
        historyFile.orNull?.asFile?.let { HistoryStore.append(it, score) }

        if (regression != null) {
            val introduced = regression.introducedFindings
            logger.lifecycle("compose-doctor: ${introduced.size} new finding(s) since baseline")
            introduced.take(10).forEach { f -> logger.lifecycle("  ${f.file}:${f.line} [${f.ruleId}]") }
            if (introduced.isNotEmpty()) {
                throw GradleException("compose-doctor found ${introduced.size} new finding(s) since baseline")
            }
        }

        if (belowGate) {
            throw GradleException(
                "compose-doctor score ${score.overall} is below the required minimum of $gate",
            )
        }
    }
}
