package org.rtkcollector.app.receiver

import org.rtkcollector.receiver.ublox.UbloxFrame
import org.rtkcollector.receiver.unicore.ReceiverProtocolHealth
import org.rtkcollector.receiver.unicore.Um980StreamParser

internal data class FirmwareVersion(val model: String, val version: String)

internal class FirmwareProtocol private constructor(val unicore: Boolean) {
    val request: ByteArray
        get() = if (unicore) "VERSIONA\r\n".toByteArray(Charsets.US_ASCII)
        else UbloxFrame.build(0x0A, 0x04, byteArrayOf())

    private val stream = if (unicore) Um980StreamParser() else null
    private var pending = byteArrayOf()

    fun accept(bytes: ByteArray): FirmwareVersion? {
        if (unicore) {
            return stream!!.accept(bytes).firstNotNullOfOrNull { record ->
                if (record.kind != "unicore_ascii" || !ReceiverProtocolHealth.isValidUnicoreAscii(record.bytes)) null
                else parseUnicore(record.text ?: "")
            }
        }
        // A bogus length before MON-VER must not hide a later complete reply.
        val data = pending + bytes
        val lastStart = data.size - 6
        for (start in 0..lastStart) {
            if (data[start] != 0xb5.toByte() || data[start + 1] != 0x62.toByte() ||
                data[start + 2] != 0x0a.toByte() || data[start + 3] != 0x04.toByte()) continue
            val length = (data[start + 4].toInt() and 255) or ((data[start + 5].toInt() and 255) shl 8)
            if (length !in 40..MAX_UBX_PAYLOAD || (length - 40) % 30 != 0) continue
            val end = start + length + 8
            if (end > data.size) continue
            val frame = data.copyOfRange(start, end)
            if (UbloxFrame.isValid(frame)) {
                parseMonVer(frame.copyOfRange(6, length + 6))?.let { return it }
            }
        }
        pending = data.copyOfRange(maxOf(0, data.size - MAX_UBX_PAYLOAD - 7), data.size)
        return null
    }

    fun checkedUnicoreVersion(line: String): FirmwareVersion? = if (unicore) parseUnicore(line) else null

    private fun parseUnicore(line: String): FirmwareVersion? {
        if (!line.startsWith("#VERSIONA,")) return null
        val semicolon = line.indexOf(';')
        val star = line.lastIndexOf('*')
        if (semicolon < 0 || star <= semicolon) return null
        val match = UNICORE_FIELDS.matchEntire(line.substring(semicolon + 1, star)) ?: return null
        val model = match.groupValues[1].trim()
        val version = match.groupValues[2].trim()
        return if (model.length in 1..32 && version.length in 1..64) FirmwareVersion(model, version) else null
    }

    private fun parseMonVer(payload: ByteArray): FirmwareVersion? {
        if (payload.size < 40 || (payload.size - 40) % 30 != 0) return null
        val software = field(payload, 0, 30) ?: return null
        field(payload, 30, 10) ?: return null
        var firmware: String? = null
        var model: String? = null
        for (offset in 40 until payload.size step 30) {
            val extension = field(payload, offset, 30) ?: return null
            if (extension.startsWith("FWVER=")) {
                val value = extension.removePrefix("FWVER=").trim()
                if (value.isEmpty() || firmware != null) return null
                firmware = value
            }
            if (extension.startsWith("MOD=")) {
                val value = extension.removePrefix("MOD=").trim()
                if (value.isEmpty() || model != null) return null
                model = value
            }
        }
        val version = firmware ?: software
        if (version.isEmpty()) return null
        return FirmwareVersion(model ?: "u-blox", version)
    }

    private fun field(bytes: ByteArray, offset: Int, size: Int): String? {
        var end = offset + size
        for (i in offset until offset + size) {
            val value = bytes[i].toInt() and 255
            if (value == 0) { end = i; break }
            if (value !in 0x20..0x7e) return null
        }
        if ((end until offset + size).any { bytes[it] != 0.toByte() }) return null
        return bytes.copyOfRange(offset, end).toString(Charsets.US_ASCII).trim()
    }

    companion object {
        private const val MAX_UBX_PAYLOAD = 1024
        private val UNICORE_FIELDS = Regex("\\\"([^\\\"]+)\\\",\\\"([^\\\"]+)\\\"(?:,.*)?")

        fun forFamily(family: String): FirmwareProtocol? = when (family.lowercase()) {
            "um980", "um980-n4", "unicore-n4" -> FirmwareProtocol(true)
            "ublox-m8t", "ublox-m8p", "ublox-m8p0", "ublox-m8p2", "ublox-f9p", "zed-f9p", "ublox-zed-f9p" -> FirmwareProtocol(false)
            else -> null
        }
    }
}
