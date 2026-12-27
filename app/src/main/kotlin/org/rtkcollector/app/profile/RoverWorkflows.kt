package org.rtkcollector.app.profile

internal fun roverWorkflowLabel(id: String): String = when (id) {
    "plain-rover" -> "Plain rover"
    "rover-ntrip" -> "Rover: NTRIP \u2192 Receiver"
    "rover-rtklib" -> "Rover: NTRIP \u2192 RTKLIB"
    "rover-ntrip-rtklib" -> "Rover: NTRIP \u2192 Receiver + RTKLIB"
    else -> id.replace('-', ' ').replaceFirstChar { it.titlecase() }
}

internal fun availableWorkflowIds(filter: ProfileDeviceFilter, canonicalIds: List<String>): List<String> =
    if (filter == ProfileDeviceFilter.UBLOX_M8T) {
        canonicalIds.filter { it == "plain-rover" || it == "rover-rtklib" }
    } else canonicalIds
