package org.rtkcollector.app.receiver

import org.rtkcollector.receiver.unicore.Um980StreamParser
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

internal fun um980SaveConfigReplyMatcher(): (ByteArray) -> Boolean {
    val parser = Um980StreamParser { frame ->
        val tail = frame.size - 3
        val expected = ((frame[tail].toInt() and 0xff) shl 16) or
            ((frame[tail + 1].toInt() and 0xff) shl 8) or (frame[tail + 2].toInt() and 0xff)
        expected == Rtcm3Extractor.crc24q(frame, tail)
    }
    return { chunk ->
        parser.accept(chunk).any { it.kind == "nmea" && it.text?.let(saveConfigOk::matches) == true }
    }
}

fun isUm980SaveConfigOkResponse(bytes: ByteArray): Boolean = um980SaveConfigReplyMatcher()(bytes)
