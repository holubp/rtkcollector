package org.rtkcollector.core.correction

import java.util.Locale

enum class StationService { PHYSICAL, VIRTUAL, NEAR, UNKNOWN }

enum class StationGga { NOT_REQUIRED, REQUIRED, UNKNOWN }

/** Legacy sourcetable phase advertisement, not an inventory of actual signals. */
enum class StationCarrier { NO_PHASE, L1, L1_L2 }

data class StationRow(
    val mountpoint: String,
    val locality: String,
    val country: String,
    val latitudeDeg: Double?,
    val longitudeDeg: Double?,
    val systems: List<String>,
    val service: StationService,
    val gga: StationGga,
    val isRtcm3: Boolean,
    val rtcmVersion: String? = null,
    val advertisedCarrier: StationCarrier? = null,
) {
    val canRank: Boolean
        get() = service == StationService.PHYSICAL && gga == StationGga.NOT_REQUIRED &&
            isRtcm3 && latitudeDeg != null && longitudeDeg != null
}

private val rtcm3Format = Regex("""RTCM\s*3(?:\.\d+)?(?:\s.*)?""", RegexOption.IGNORE_CASE)
private val advertisedRtcmVersion = Regex("""^RTCM\s*(3(?:\.\d{1,2})?)(?:\s|$)""", RegexOption.IGNORE_CASE)
private val labelledService = Regex("""^(VRS|NEAR)(?:$|[^A-Z]|RTCM)""")
private val systemToken = Regex("[A-Z0-9]{1,12}")

internal fun parseStationRows(text: String): List<StationRow> {
    val stations = linkedMapOf<String, StationRow>()
    for (line in text.lineSequence()) {
        if (line.length > 4_096 || !line.startsWith("STR;")) continue
        val fields = line.split(';', limit = 14)
        if (fields.size < 13) continue
        val name = fields[1]
        if (name.length !in 1..100 || name.any { it !in '!'..'~' || it in "/?#" }) continue
        val carrier = when (fields[5].trim()) {
            "0" -> StationCarrier.NO_PHASE
            "1" -> StationCarrier.L1
            "2" -> StationCarrier.L1_L2
            else -> null
        }
        val previous = stations[name]
        if (previous != null) {
            if (previous.advertisedCarrier != carrier) {
                stations[name] = previous.copy(advertisedCarrier = null)
            }
            continue
        }
        val latitude = fields[9].trim().toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
        val longitude = fields[10].trim().toDoubleOrNull()
            ?.takeIf { it in -360.0..360.0 }
            ?.let { if (it > 180) it - 360 else if (it < -180) it + 360 else it }
        val coordinatesKnown = latitude != null && longitude != null
        val serviceLabel = labelledService.find(name.uppercase(Locale.ROOT))?.groupValues?.get(1)
        stations[name] = StationRow(
            mountpoint = name,
            locality = displayField(fields[2]),
            country = displayField(fields[8]),
            latitudeDeg = latitude.takeIf { coordinatesKnown },
            longitudeDeg = longitude.takeIf { coordinatesKnown },
            systems = fields[6].split('+', limit = 16)
                .map { it.trim().uppercase(Locale.ROOT) }
                .filter(systemToken::matches).distinct(),
            service = when {
                serviceLabel == "NEAR" -> StationService.NEAR
                serviceLabel == "VRS" || fields[12].trim() == "1" -> StationService.VIRTUAL
                fields[12].trim() == "0" -> StationService.PHYSICAL
                else -> StationService.UNKNOWN
            },
            gga = when (fields[11].trim()) {
                "0" -> StationGga.NOT_REQUIRED
                "1" -> StationGga.REQUIRED
                else -> StationGga.UNKNOWN
            },
            isRtcm3 = rtcm3Format.matches(fields[3].trim()),
            rtcmVersion = advertisedRtcmVersion.find(fields[3].trim())?.groupValues?.get(1),
            advertisedCarrier = carrier,
        )
    }
    return stations.values.toList()
}

private fun displayField(text: String): String =
    text.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
        .trim().take(80)
