package org.rtkcollector.app.recording

import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

enum class SessionNmeaSource(
    val artifactFileName: String,
    val exportSuffix: String,
    val displayName: String,
) {
    RECEIVER_SOLUTION(
        artifactFileName = SessionArtifactFile.RECEIVER_SOLUTION_NMEA.fileName,
        exportSuffix = "receiver-solution",
        displayName = "Receiver solution",
    ),
    RTKLIB_REALTIME(
        artifactFileName = SessionArtifactFile.RTKLIB_SOLUTION_NMEA.fileName,
        exportSuffix = "rtklib-realtime",
        displayName = "RTKLIB real-time",
    ),
    RTKLIB_POSTPROCESSED_FORWARD(
        artifactFileName = SessionArtifactFile.RTKLIB_POSTPROCESSED_FORWARD_NMEA.fileName,
        exportSuffix = "rtklib-postprocessed-forward",
        displayName = "RTKLIB postprocessed forward",
    ),
    RTKLIB_POSTPROCESSED_COMBINED(
        artifactFileName = SessionArtifactFile.RTKLIB_POSTPROCESSED_COMBINED_NMEA.fileName,
        exportSuffix = "rtklib-postprocessed-combined",
        displayName = "RTKLIB postprocessed forward/backward",
    ),
    UM980_3F(
        artifactFileName = SessionArtifactFile.UM980_3F_NMEA.fileName,
        exportSuffix = "rtklib-um980-3f",
        displayName = "UM980 3F (unfiltered RTKLIB)",
    ),
}

data class SessionNmeaSharePlan(
    val source: SessionNmeaSource,
    val sourceNmea: Path,
    val outputNmea: Path,
) {
    init {
        require(sourceNmea.fileName.toString() == source.artifactFileName) {
            "NMEA share source ${source.displayName} must use ${source.artifactFileName}."
        }
        require(outputNmea.fileName.toString().endsWith(".nmea")) {
            "NMEA share output must use .nmea suffix."
        }
    }
}

data class SessionNmeaShareSelection(
    val plans: List<SessionNmeaSharePlan>,
    val skippedCount: Int,
) {
    val hasShareableNmea: Boolean
        get() = plans.isNotEmpty()

    companion object {
        fun fromSessionDirectories(
            sessionDirectories: List<Path>,
            outputDirectory: Path,
            requestedSources: Set<SessionNmeaSource>? = null,
        ): SessionNmeaShareSelection {
            val availableBySession = sessionDirectories.map { session ->
                session to availableSources(session, requestedSources)
            }
            val receiverOnlyAcrossSelection = availableBySession
                .filter { (_, sources) -> sources.isNotEmpty() }
                .all { (_, sources) -> sources == listOf(SessionNmeaSource.RECEIVER_SOLUTION) }
            val plans = mutableListOf<SessionNmeaSharePlan>()
            var skipped = 0
            availableBySession.forEach { (session, sources) ->
                if (sources.isEmpty()) {
                    skipped++
                } else {
                    sources.forEach { source ->
                        val outputName = exportName(
                            sessionName = session.fileName.toString(),
                            source = source,
                            useLegacyReceiverName = receiverOnlyAcrossSelection && source == SessionNmeaSource.RECEIVER_SOLUTION,
                        )
                        plans += SessionNmeaSharePlan(
                            source = source,
                            sourceNmea = session.resolve(source.artifactFileName),
                            outputNmea = outputDirectory.resolve(outputName),
                        )
                    }
                }
            }
            return SessionNmeaShareSelection(plans = plans, skippedCount = skipped)
        }

        fun availableSources(
            sessionDirectory: Path,
            requestedSources: Set<SessionNmeaSource>? = null,
        ): List<SessionNmeaSource> {
            require(Files.isDirectory(sessionDirectory)) { "NMEA share source must be a session directory." }
            val allowed = requestedSources ?: SessionNmeaSource.entries.toSet()
            return SessionNmeaSource.entries.filter { source ->
                source in allowed && (
                    sessionDirectory.resolve(source.artifactFileName).let { Files.isRegularFile(it) && Files.size(it) > 0L } ||
                        (source == SessionNmeaSource.RECEIVER_SOLUTION && CompactSessionExports.hasReceiverNmea(sessionDirectory))
                    )
            }
        }

        fun exportName(
            sessionName: String,
            source: SessionNmeaSource,
            useLegacyReceiverName: Boolean,
        ): String =
            if (useLegacyReceiverName) {
                "$sessionName.nmea"
            } else {
                "$sessionName-${source.exportSuffix}.nmea"
            }
    }
}

object SessionNmeaExporter {
    fun exportAll(
        plans: List<SessionNmeaSharePlan>,
        onBeforeExport: (Int) -> Unit = {},
    ): List<Path> = exportAll(plans, onBeforeExport, ::export)

    internal fun exportAll(
        plans: List<SessionNmeaSharePlan>,
        onBeforeExport: (Int) -> Unit,
        exportOne: (SessionNmeaSharePlan) -> Path,
    ): List<Path> {
        val outputs = mutableListOf<Path>()
        try {
            plans.forEachIndexed { index, plan ->
                onBeforeExport(index)
                outputs.add(exportOne(plan))
            }
            return outputs
        } catch (error: Throwable) {
            outputs.forEach { path ->
                runCatching { Files.deleteIfExists(path) }.exceptionOrNull()?.let(error::addSuppressed)
            }
            throw error
        }
    }

    fun export(plan: SessionNmeaSharePlan): Path {
        val sessionDirectory = plan.sourceNmea.parent ?: error("NMEA share source must have a session directory.")
        return ActiveRecordingSessionRegistry.withDestructiveOperation(
            sessionDirectory.toString(),
            "share",
        ) {
            ActiveRecordingSessionRegistry.requireInactive(sessionDirectory.toString(), "share")
            val outputDirectory = plan.outputNmea.parent ?: error("NMEA share output must have a cache directory.")
            Files.createDirectories(outputDirectory)
            val temporary = Files.createTempFile(
                outputDirectory,
                plan.outputNmea.fileName.toString(),
                ".tmp",
            )
            try {
                ActiveRecordingSessionRegistry.requireInactive(sessionDirectory.toString(), "share")
                if (plan.source == SessionNmeaSource.RECEIVER_SOLUTION &&
                    (!Files.isRegularFile(plan.sourceNmea) || Files.size(plan.sourceNmea) == 0L)
                ) {
                    CompactSessionExports.copyReceiverNmea(sessionDirectory, temporary)
                } else {
                    Files.copy(plan.sourceNmea, temporary, StandardCopyOption.REPLACE_EXISTING)
                }
                Files.move(
                    temporary,
                    plan.outputNmea,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                plan.outputNmea
            } catch (error: Throwable) {
                runCatching { Files.deleteIfExists(temporary) }.exceptionOrNull()?.let(error::addSuppressed)
                runCatching { Files.deleteIfExists(plan.outputNmea) }.exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
        }
    }
}
