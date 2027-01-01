package org.rtkcollector.app.diagnostics

import org.rtkcollector.core.correction.Rtcm3Extractor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal enum class LoadInputKind { RX, TX, CORRECTION, INCIDENT }

internal data class LoadInput(
    val relativeNs: Long,
    val kind: LoadInputKind,
    val bytes: ByteArray = byteArrayOf(),
    val incident: Long = 0L,
)

internal data class LoadFingerprint(val length: Long, val sha256: String)

internal object DiagnosticLoadFixture {
    const val DURATION_NS = 20_000_000_000L
    const val SINK_DELAY_NS = 5_000_000L
    const val DISTINCT = 200
    const val REPEATS = 2_000

    fun schedule(): List<LoadInput> = buildList {
        repeat(400) { i ->
            add(LoadInput(i * 50_000_000L, LoadInputKind.RX, bestnav(i)))
        }
        repeat(40) { i ->
            add(LoadInput(i * 500_000_000L + 1_000_000L, LoadInputKind.RX, observations(i)))
        }
        repeat(20) { i ->
            add(LoadInput(i * 1_000_000_000L + 2_000_000L, LoadInputKind.CORRECTION,
                correction(if (i % 2 == 0) 1005 else 1074, i)))
        }
        repeat(10) { i ->
            add(LoadInput(i * 2_000_000_000L + 3_000_000L, LoadInputKind.TX,
                "VERSIONA\r\n".toByteArray(Charsets.US_ASCII)))
        }
        repeat(DISTINCT) { i ->
            val start = i * 100_000_000L
            add(LoadInput(start, LoadInputKind.INCIDENT, incident = i + 1L))
            repeat(10) { j ->
                add(LoadInput(start + (j + 1) * 9_000_000L, LoadInputKind.INCIDENT, incident = i + 1L))
            }
        }
    }.sortedBy(LoadInput::relativeNs)

    fun expectedStreams(input: List<LoadInput>): Map<String, LoadFingerprint> {
        fun fingerprint(kinds: Set<LoadInputKind>): LoadFingerprint {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            for (event in input) if (event.kind in kinds) {
                digest.update(event.bytes)
                size += event.bytes.size
            }
            return LoadFingerprint(size, hex(digest.digest()))
        }
        return mapOf(
            "rx" to fingerprint(setOf(LoadInputKind.RX)),
            "tx" to fingerprint(setOf(LoadInputKind.TX, LoadInputKind.CORRECTION)),
            "correction" to fingerprint(setOf(LoadInputKind.CORRECTION)),
        )
    }

    fun scheduleSha256(input: List<LoadInput>): String {
        // All strings are closed enums or hexadecimal, and keys are in canonical order.
        val canonical = input.joinToString(",", "[", "]") { event ->
            val time = event.relativeNs
            val kind = event.kind.name.lowercase(java.util.Locale.ROOT)
            if (event.kind == LoadInputKind.INCIDENT)
                """{"incident":${event.incident},"kind":"$kind","relative_ns":$time}"""
            else """{"bytes":"${hex(event.bytes)}","kind":"$kind","relative_ns":$time}"""
        }
        return hex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8)))
    }

    private fun bestnav(epoch: Int): ByteArray = unicoreFrame(2118, 120, epoch * 50) { frame ->
        frame.putInt(28, 16)
        frame.putDouble(32, 49.0 + epoch * .0000001)
        frame.putDouble(40, 15.0)
        frame.putDouble(48, 720.0)
        frame.putFloat(56, 44.0f)
        frame.putFloat(64, 0.8f)
        frame.putFloat(68, 0.7f)
        frame.putFloat(72, 1.2f)
        frame.put(89, 8)
    }

    private fun observations(epoch: Int): ByteArray {
        val count = 24
        return unicoreFrame(12, 4 + count * 40, epoch * 500) { data ->
            data.putInt(24, count)
            repeat(count) { i ->
                val start = 28 + i * 40
                data.putShort(start + 2, (i + 1).toShort())
                data.putDouble(start + 4, 22_000_000.0 + i * 100 + epoch)
                data.putShort(start + 28, (4_400 - i * 10).toShort())
                data.putInt(start + 36, 0x0000_1c00)
            }
        }
    }

    private inline fun unicoreFrame(id: Int, payload: Int, offsetMillis: Int, fill: (ByteBuffer) -> Unit): ByteArray {
        val bytes = ByteArray(24 + payload + 4)
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 0xaa.toByte()
        bytes[1] = 0x44
        bytes[2] = 0xb5.toByte()
        data.putShort(4, id.toShort())
        data.putShort(6, payload.toShort())
        bytes[9] = 160.toByte()
        data.putShort(10, 2300)
        data.putInt(12, 300_000_000 + offsetMillis)
        fill(data)
        var crc = 0u
        for (i in 0 until bytes.size - 4) {
            crc = crc xor bytes[i].toUByte().toUInt()
            repeat(8) { crc = (crc shr 1) xor if (crc and 1u != 0u) 0xedb88320u else 0u }
        }
        data.putInt(bytes.size - 4, crc.toInt())
        return bytes
    }

    private fun correction(type: Int, index: Int): ByteArray {
        val payload = if (type == 1005) 19 else 22
        val bytes = ByteArray(3 + payload + 3)
        bytes[0] = 0xd3.toByte()
        bytes[2] = payload.toByte()
        bytes[3] = (type ushr 4).toByte()
        bytes[4] = ((type and 15) shl 4).toByte()
        bytes[5] = index.toByte()
        val crcOffset = bytes.size - 3
        val crc = Rtcm3Extractor.crc24q(bytes, crcOffset)
        repeat(3) { i -> bytes[crcOffset + i] = (crc ushr ((2 - i) * 8)).toByte() }
        return bytes
    }

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }
}
