package org.rtkcollector.app.recording

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import org.json.JSONObject
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.CorrectionSpan
import org.rtkcollector.core.session.MAX_CORRECTION_INDEX_BYTES
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.StreamFingerprint
import org.rtkcollector.core.session.fingerprintCorrectionInput
import org.rtkcollector.core.session.readCorrectionSpans

internal data class VerifiedIndexedCorrection(
    val rover: Path,
    val corrections: Path,
    val spans: List<CorrectionSpan>,
)

internal fun verifyIndexedCorrection(session: Path): VerifiedIndexedCorrection? {
    val index = session.resolve(SessionArtifactFile.CORRECTION_SEGMENTS_JSONL.fileName)
    val metadataPath = session.resolve(SessionArtifactFile.SESSION_JSON.fileName)
    val metadata = if (Files.notExists(metadataPath, NOFOLLOW_LINKS)) null else CompactSessionExports.metadata(session)
    if ((metadata == null || metadata.isNull("correctionIndexVersion")) && Files.notExists(index, NOFOLLOW_LINKS)) {
        require(!hasLegacySourceChange(session, metadata)) {
            "The recording changed correction sources without a verified boundary index. Existing solutions were preserved."
        }
        return null
    }

    requireNotNull(metadata) { "Correction index metadata is missing." }
    require(metadata.exactLength("correctionIndexVersion") == 1L) { "Unknown correction index version." }
    require(metadata.optString("stopOutcome") == "FINALIZED" && !metadata.isNull("stoppedAt") &&
        metadata.optString("stoppedAt").isNotBlank()) {
        "Correction index has no confirmed finalization."
    }
    require(metadata.optString("observationStorage") != "SOLUTION_ONLY") { "Indexed replay requires retained raw observations." }
    val rover = session.resolve(SessionArtifactFile.RECEIVER_RX_RAW.fileName)
    val corrections = session.resolve(SessionArtifactFile.CORRECTION_INPUT_RAW.fileName)
    val roverProof = metadata.fingerprint("indexedReceiver")
    val correctionProof = metadata.fingerprint("indexedCorrection")
    val indexProof = metadata.fingerprint("correctionIndex")
    require(indexProof.lengthBytes <= MAX_CORRECTION_INDEX_BYTES) { "Correction index length exceeds its verification limit." }

    // Only the authoritative files (including exact restored copies) qualify, never a best-effort mirror.
    requireFingerprint(index, indexProof)
    requireFingerprint(rover, roverProof)
    requireFingerprint(corrections, correctionProof)
    val spans = Files.newInputStream(index).use(::readCorrectionSpans)
    require((spans.lastOrNull()?.end?.correctionEnd ?: 0L) == correctionProof.lengthBytes &&
        spans.all { it.end.rxEnd <= roverProof.lengthBytes }) { "Correction index offsets do not cover the retained inputs." }

    RandomAccessFile(corrections.toFile(), "r").use { raw ->
        spans.forEach { span ->
            val admitted = span.decision as? SegmentDecision.Admit ?: return@forEach
            for (range in admitted.probeRanges) {
                val count = range.endExclusive - range.start
                require(count in 8..MAX_RTCM_FRAME_SIZE.toLong()) { "Invalid admitted frame length." }
                val frame = raw.readSpan(range.start, count.toInt())
                require(validFrame(frame)) { "Admitted correction range is not exactly one complete RTCM3 frame." }
            }
            verifyResumeBoundary(raw, span, admitted.resumeAt)
        }
    }
    return VerifiedIndexedCorrection(rover, corrections, spans)
}

private const val MAX_RTCM_FRAME_SIZE = 1029

private fun validFrame(bytes: ByteArray): Boolean {
    if (bytes.size < 8 || bytes[0] != 0xd3.toByte() || bytes[1].toInt() and 0xfc != 0) return false
    val length = ((bytes[1].toInt() and 0x03) shl 8) + (bytes[2].toInt() and 0xff) + 6
    if (length != bytes.size) return false
    return Rtcm3Extractor().accept(bytes).singleOrNull()?.crcValid == true
}

private fun verifyResumeBoundary(raw: RandomAccessFile, span: CorrectionSpan, resumeAt: Long) {
    val from = maxOf(span.begin.correctionEnd, resumeAt - MAX_RTCM_FRAME_SIZE + 1)
    val prefixBytes = (resumeAt - from).toInt()
    if (prefixBytes == 0) return
    val availableAfter = minOf(MAX_RTCM_FRAME_SIZE - 1L, span.end.correctionEnd - resumeAt)
    val window = raw.readSpan(from, prefixBytes + availableAfter.toInt())
    for (offset in 0 until prefixBytes) {
        if (offset + 2 >= window.size || window[offset] != 0xd3.toByte() || window[offset + 1].toInt() and 0xfc != 0) continue
        val length = ((window[offset + 1].toInt() and 0x03) shl 8) + (window[offset + 2].toInt() and 0xff) + 6
        val end = offset + length
        require(end <= prefixBytes || end > window.size || !validFrame(window.copyOfRange(offset, end))) {
            "Correction suffix resumes inside a complete frame."
        }
    }
}

private fun RandomAccessFile.readSpan(offset: Long, count: Int): ByteArray =
    ByteArray(count).also { seek(offset); readFully(it) }

private fun JSONObject.fingerprint(prefix: String): StreamFingerprint =
    StreamFingerprint(exactLength("${prefix}Bytes"), getString("${prefix}Sha256"))

private fun JSONObject.exactLength(key: String): Long = when (val value = opt(key)) {
    is Long -> value
    is Int -> value.toLong()
    else -> throw IllegalArgumentException("Invalid correction input integrity metadata.")
}

private fun requireFingerprint(path: Path, expected: StreamFingerprint) {
    require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == expected.lengthBytes &&
        Files.newInputStream(path).use(::fingerprintCorrectionInput) == expected) {
        "Missing or changed authoritative input: ${path.fileName}."
    }
}

private fun hasLegacySourceChange(session: Path, metadata: JSONObject?): Boolean {
    val setup = metadata?.optJSONObject("settingsOwnership")
    val started = setup?.optJSONObject("started")?.optJSONObject("profileIds")
    val latest = setup?.optJSONObject("latestAccepted")?.optJSONObject("profileIds")
    if (started != null && latest != null &&
        listOf("NTRIP_CASTER", "NTRIP_MOUNTPOINT").any { started.optString(it) != latest.optString(it) }) return true

    val events = session.resolve(SessionArtifactFile.EVENTS_JSONL.fileName)
    if (!Files.isRegularFile(events, NOFOLLOW_LINKS)) return false
    require(Files.size(events) <= 128L * 1024 * 1024) { "Legacy source history is too large to verify." }
    // The historic event file is advisory and can end in malformed bytes.
    // The ASCII event discriminator is still detectable without decoding other records.
    return Files.newBufferedReader(events, Charsets.ISO_8859_1).use { reader ->
        val line = StringBuilder()
        var ended = false
        var switched = false
        while (!ended && !switched) {
            val char = reader.read()
            if (char == -1 || char == '\n'.code) {
                if (line.contains("ntrip-config-updated")) {
                    switched = runCatching { JSONObject(line.toString()).optString("type") == "ntrip-config-updated" }
                        .getOrDefault(true)
                }
                ended = char == -1
                line.setLength(0)
            } else {
                require(line.length < 65_536) { "Legacy source history has an oversized record." }
                line.append(char.toChar())
            }
        }
        switched
    }
}
