package org.rtkcollector.app.mocklocation

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import kotlin.math.abs

/** Source time for already validated navigation frames, not the dashboard's receipt time. */
internal data class MockDeviceTime(val epoch: Long, val utcMillis: Long) {
    companion object {
        private const val GPS_ORIGIN_MS = 315_964_800_000L
        private const val WEEK_MS = 604_800_000L

        fun navPvt(frame: ByteArray, utc: String?): MockDeviceTime? {
            if (frame.size < 100 || frame[17].toInt() and 0x07 != 0x07 || frame[16].toInt() == 60) return null
            val utcMs = utc?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
            val tow = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getInt(6).toLong()
            if (tow !in 0 until WEEK_MS) return null
            // Use the nearest week only to disambiguate iTOW identity, never to derive UTC.
            val week = (utcMs - GPS_ORIGIN_MS - tow + WEEK_MS / 2) / WEEK_MS
            val epoch = GPS_ORIGIN_MS + week * WEEK_MS + tow
            if (week <= 0 || abs(epoch - utcMs) >= 60_000L) return null
            return MockDeviceTime(epoch, utcMs)
        }

        fun unicoreBinary(frame: ByteArray): MockDeviceTime? {
            // N4 binary header: GPS reference (0), fine time (160), reported leap seconds.
            if (!hasQualifiedUnicoreGpst(frame)) return null
            val header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
            return unicoreGpst(
                header.getShort(10).toUShort().toInt(), header.getInt(12).toUInt().toLong(),
                frame[21].toUByte().toInt(),
            )
        }

        fun hasQualifiedUnicoreGpst(frame: ByteArray) =
            frame.size >= 28 && frame[8] == 0.toByte() && frame[9].toUByte().toInt() == 160

        private fun unicoreGpst(week: Int, tow: Long, leapSeconds: Int): MockDeviceTime? {
            if (week !in 1 until 65535 || tow !in 0 until WEEK_MS || leapSeconds !in 1..60) return null
            val gpst = GPS_ORIGIN_MS + week * WEEK_MS + tow
            return MockDeviceTime(gpst, gpst - leapSeconds * 1000)
        }
    }
}
