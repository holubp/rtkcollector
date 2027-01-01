package org.rtkcollector.app.receiver

import org.json.JSONArray
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal data class Um980ListedFirmware(val installed: String, val newer: String)

internal enum class FirmwareArchiveOutcome { COMPARED, LOOKUP_FAILED, COMPARISON_UNAVAILABLE }

internal data class FirmwareArchiveResult(
    val message: String,
    val update: Um980ListedFirmware? = null,
    val outcome: FirmwareArchiveOutcome = FirmwareArchiveOutcome.COMPARED,
)

internal object FirmwareArchive {
    const val LINK = "https://github.com/AlksSAV/gnss-firmware/tree/main/Firmware/Unicore/um980"

    private const val API_URL = "https://api.github.com/repos/AlksSAV/gnss-firmware/contents/Firmware/Unicore/um980?ref=main"
    private const val MAX_BYTES = 256 * 1024
    private val versionPattern = Regex("^R([0-9]+\\.[0-9]+)Build([0-9]+)$")
    private val packagePattern = Regex("^UM980_R([0-9]+\\.[0-9]+)Build([0-9]+)\\.pkg$")

    fun check(installed: String): FirmwareArchiveResult {
        val connection = try {
            (URL(API_URL).openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 5_000
                readTimeout = 5_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "RtkCollector")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
        } catch (_: Exception) {
            return lookupFailure("Could not check the firmware archive.")
        }

        return try {
            if (connection.responseCode != HttpsURLConnection.HTTP_OK) {
                return lookupFailure("Could not check the firmware archive (HTTP ${connection.responseCode}).")
            }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_BYTES) {
                        return lookupFailure("Could not check the firmware archive (response too large).")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            compareResult(installed, bytes.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            lookupFailure("Could not check the firmware archive.")
        } finally {
            connection.disconnect()
        }
    }

    fun compare(installed: String, listing: String): String = compareResult(installed, listing).message

    private fun lookupFailure(message: String) = FirmwareArchiveResult(message, outcome = FirmwareArchiveOutcome.LOOKUP_FAILED)

    private fun comparisonUnavailable(message: String) =
        FirmwareArchiveResult(message, outcome = FirmwareArchiveOutcome.COMPARISON_UNAVAILABLE)

    fun compareResult(installed: String, listing: String): FirmwareArchiveResult {
        val unknown = comparisonUnavailable("Could not compare: the installed firmware version is not in a recognized format.")
        val installedMatch = versionPattern.matchEntire(installed.trim())
            ?: return unknown
        val installedSeries = installedMatch.groupValues[1]
        val installedBuild = installedMatch.groupValues[2].toLongOrNull()
            ?: return unknown

        val files = try {
            JSONArray(listing)
        } catch (_: Exception) {
            return comparisonUnavailable("The firmware archive listing has no usable entries.")
        }
        val builds = mutableListOf<Long>()
        for (index in 0 until files.length()) {
            val item = files.optJSONObject(index) ?: continue
            if (item.optString("type") != "file") continue
            val match = packagePattern.matchEntire(item.optString("name")) ?: continue
            if (match.groupValues[1] != installedSeries) continue
            match.groupValues[2].toLongOrNull()?.let(builds::add)
        }
        val newest = builds.maxOrNull()
            ?: return comparisonUnavailable("The firmware archive listing has no usable builds in series $installedSeries.")
        return if (newest > installedBuild) {
            val newerVersion = "R${installedSeries}Build$newest"
            FirmwareArchiveResult(
                "A newer build is listed in series $installedSeries: $newerVersion. The listing does not establish compatibility or vendor approval.",
                Um980ListedFirmware(installed.trim(), newerVersion),
            )
        } else {
            FirmwareArchiveResult("Installed firmware is already at or above the highest listed build in series $installedSeries. The listing does not establish compatibility or vendor approval.")
        }
    }
}
