package org.rtkcollector.app.recording

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.json.JSONObject
import org.rtkcollector.app.profile.RecordingPolicyProfile
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.declaredRawReplayBlock
import org.rtkcollector.receiver.unicore.Um980NmeaExportOptions

internal object SessionExportRecovery {
    fun options(metadata: JSONObject?, fallback: Um980NmeaExportOptions): Um980NmeaExportOptions {
        val quality = metadata?.optInt("pppNmeaGgaQuality")
        return if (quality != null && quality in RecordingPolicyProfile.ALLOWED_PPP_NMEA_GGA_QUALITIES) {
            Um980NmeaExportOptions(pppGgaQuality = quality)
        } else fallback
    }

    fun receiverNmea(dir: Path, family: String?, fallback: Um980NmeaExportOptions): Boolean {
        val output = dir.resolve("receiver-solution.nmea")
        return ActiveRecordingSessionRegistry.withDestructiveOperation(dir.toString(), "regenerate NMEA") {
            require(!Files.isSymbolicLink(dir) && !Files.isSymbolicLink(output))
            val metadata = if (Files.notExists(dir.resolve("session.json"), NOFOLLOW_LINKS)) null
                else CompactSessionExports.metadata(dir)
            declaredRawReplayBlock(metadata)?.let { throw IllegalArgumentException(it) }
            val raw = dir.resolve("receiver-rx.raw")
            require(Files.isRegularFile(raw, NOFOLLOW_LINKS))
            val replayOptions = options(metadata, fallback)
            if (Files.exists(output, NOFOLLOW_LINKS) && Files.size(output) > 0) {
                require(Files.isRegularFile(output, NOFOLLOW_LINKS))
                if (metadata?.optString("stopOutcome") != "FINALIZED") return@withDestructiveOperation false
                // While packed, the recording owns the original name. Never back up a replay there.
                if (CompactSessionExports.hasReceiverNmea(dir)) {
                    val candidate = Files.createTempFile(dir, ".nmea-", ".tmp")
                    try {
                        val count = Files.newInputStream(raw).use { input ->
                            Files.newOutputStream(candidate).buffered().use { out ->
                                ReceiverNmeaReexporter.reexportReceiverRxRaw(input, out, family, options = replayOptions)
                            }
                        }
                        if (count == 0L) return@withDestructiveOperation false
                        require(CompactSessionExports.sameBytes(output, candidate)) {
                            "Existing NMEA differs from replay. Restore exports first. Both versions were preserved."
                        }
                        return@withDestructiveOperation true
                    } finally {
                        Files.deleteIfExists(candidate)
                    }
                }
                // Preserve the actual recording even if the current parser emits a shorter solution.
                val original = dir.resolve("receiver-solution.original.nmea")
                if (Files.notExists(original, NOFOLLOW_LINKS)) {
                    val tmp = Files.createTempFile(dir, ".nmea-", ".tmp")
                    try {
                        Files.copy(output, tmp, StandardCopyOption.REPLACE_EXISTING)
                        CompactSessionExports.publish(tmp, original)
                    } finally {
                        Files.deleteIfExists(tmp)
                    }
                }
                require(Files.isRegularFile(original, NOFOLLOW_LINKS) && CompactSessionExports.sameBytes(output, original)) {
                    "The existing NMEA differs from the original. Both files were preserved."
                }
            }
            ReceiverNmeaReexporter.reexportReceiverRxRaw(raw, output, family, replayOptions).sentencesWritten > 0
        }
    }

    fun rebuildMissing(dir: Path): Int =
        ActiveRecordingSessionRegistry.withDestructiveOperation(dir.toString(), "rebuild JSON") {
            require(!CompactSessionExports.isPacked(dir)) { "Restore the recorded exports first." }
            val metadata = CompactSessionExports.metadata(dir)
            declaredRawReplayBlock(metadata)?.let { throw IllegalArgumentException(it) }
            require(CompactSessionExports.isUm980(metadata.optString("receiverDriverId"))) { "UM980 recording required." }
            val rx = dir.resolve("receiver-rx.raw")
            require(Files.isRegularFile(rx, NOFOLLOW_LINKS) && Files.size(rx) > 0) { "Missing receiver-rx.raw" }
            val corrections = dir.resolve("correction-input.raw").takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
            // Replayed quality lacks the original producer interleaving and upload decisions.
            val targets = listOf("receiver-solution.jsonl", "receiver-ppp-solution.jsonl", "quality-replayed.jsonl")
                .map(dir::resolve)
            val temps = mutableListOf<Path>()
            try {
                fun output() = Files.createTempFile(dir, ".replay-", ".tmp").also(temps::add)
                    .let { Files.newOutputStream(it).buffered() }
                Files.newInputStream(rx).use { receiver ->
                    corrections?.let { Files.newInputStream(it) }.use { base ->
                        output().use { solution ->
                            output().use { ppp ->
                                output().use { quality ->
                                    Um980ExportReplay.replay(receiver, base, solution, ppp, quality)
                                }
                            }
                        }
                    }
                }
                targets.zip(temps).count { (target, tmp) ->
                    if (Files.size(tmp) == 0L) return@count false
                    if (Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.size(target) == 0L) {
                        Files.delete(target)
                    }
                    if (!Files.notExists(target, NOFOLLOW_LINKS)) false else {
                        CompactSessionExports.publish(tmp, target)
                        true
                    }
                }
            } finally {
                temps.forEach(Files::deleteIfExists)
            }
        }
}
