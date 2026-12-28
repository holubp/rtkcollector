package org.rtkcollector.app.receiver

import org.rtkcollector.receiver.unicore.Um980StreamParser
import org.rtkcollector.receiver.unicore.ReceiverProtocolHealth
import org.rtkcollector.receiver.unicore.Um980StreamRecord
import org.rtkcollector.core.correction.Rtcm3Extractor

/** Match split markers with a bounded overlap, not a repeatedly copied history of the entire stream. */
internal fun awaitUm980Reply(
    timeoutMillis: Long,
    read: () -> ByteArray,
    matches: (ByteArray) -> Boolean,
    waitForInput: () -> Boolean = { Thread.sleep(50); true },
    overlapBytes: Int = 128,
): Boolean {
    val start = System.nanoTime()
    var tail = byteArrayOf()
    while ((System.nanoTime() - start) / 1_000_000 < timeoutMillis) {
        val chunk = read()
        if (chunk.isEmpty()) {
            if (!waitForInput()) break
            continue
        }
        val window = tail + chunk
        if (matches(window)) return true
        tail = window.copyOfRange((window.size - overlapBytes).coerceAtLeast(0), window.size)
    }
    return false
}

fun um980VersionProbeBytes(): ByteArray =
    "VERSION\r\n".toByteArray(Charsets.US_ASCII)

fun isPlausibleUm980MaintenanceResponse(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    val ascii = bytes.toString(Charsets.US_ASCII)
    return ascii.contains("UM980", ignoreCase = true) ||
        ascii.contains("Unicore", ignoreCase = true) ||
        ascii.contains("#VERSION", ignoreCase = true)
}

fun isUm980CommandOkResponse(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    val normalized = bytes
        .toString(Charsets.US_ASCII)
        .replace(" ", "")
    return normalized.contains(",response:OK", ignoreCase = true)
}

private val saveConfigOk = Regex(
    """\${'$'}command,[ \t]*SAVECONFIG[ \t]*,[ \t]*response:[ \t]*OK\*[0-9A-F]{2}\r?\n""",
    RegexOption.IGNORE_CASE,
)

internal fun um980ReplyStreamParser() = Um980StreamParser { frame ->
        val tail = frame.size - 3
        val expected = ((frame[tail].toInt() and 0xff) shl 16) or
            ((frame[tail + 1].toInt() and 0xff) shl 8) or (frame[tail + 2].toInt() and 0xff)
        expected == Rtcm3Extractor.crc24q(frame, tail)
}

internal fun isUm980SaveConfigRecord(text: String?): Boolean = text?.let(saveConfigOk::matches) == true

/** Advisory overflow can leave a parser beginning inside a physical frame. */
internal class Um980SaveReplyFraming {
    private var trusted = true
    fun loseContinuity() { trusted = false }
    fun accept(record: Um980StreamRecord, validTelemetry: Boolean): Boolean {
        val acknowledged = trusted && record.kind == "nmea" && isUm980SaveConfigRecord(record.text)
        if (validTelemetry || record.kind == "rtcm3") trusted = true
        return acknowledged
    }
}

internal fun validUm980Telemetry(record: Um980StreamRecord): Boolean = when (record.kind) {
    "nmea" -> record.text?.startsWith("\$command,", ignoreCase = true) != true &&
        ReceiverProtocolHealth.isValidNmea(record.bytes)
    "unicore_ascii" -> ReceiverProtocolHealth.isValidUnicoreAscii(record.bytes)
    "unicore_binary" -> true
    else -> false
}

internal fun um980SaveConfigReplyMatcher(): (ByteArray) -> Boolean {
    val parser = um980ReplyStreamParser()
    return { chunk ->
        parser.accept(chunk).any { it.kind == "nmea" && isUm980SaveConfigRecord(it.text) }
    }
}

fun isUm980SaveConfigOkResponse(bytes: ByteArray): Boolean = um980SaveConfigReplyMatcher()(bytes)

/** Covers all reads on one idle maintenance connection, including earlier version probes. */
internal class Um980MaintenanceReplyStream(private val source: () -> ByteArray) {
    private var parser = um980ReplyStreamParser()
    private val framing = Um980SaveReplyFraming()
    private var saveReplyAt = -1L
    var rxEnd = 0L
        private set

    fun read(): ByteArray {
        val chunk = source()
        parser.accept(chunk).forEach {
            if (framing.accept(it, validUm980Telemetry(it))) saveReplyAt = rxEnd + it.startInInput
        }
        rxEnd += chunk.size
        return chunk
    }

    fun discardPartialFrame() {
        parser = um980ReplyStreamParser()
        framing.loseContinuity()
    }
    fun acknowledgedSaveSince(rxStart: Long): Boolean = saveReplyAt >= rxStart
}
