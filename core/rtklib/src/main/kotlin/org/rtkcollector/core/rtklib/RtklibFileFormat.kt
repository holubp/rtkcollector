package org.rtkcollector.core.rtklib

enum class RtklibFileFormat(val nmea: Boolean, val pos: Boolean, val label: String) {
    NMEA_ONLY(true, false, "NMEA only"),
    POS_ONLY(false, true, "POS only"),
    BOTH(true, true, "NMEA + POS"),
}
