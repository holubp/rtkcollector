package org.rtkcollector.app.profile

/** Field presets, opt-in. The original factory profile and default are unchanged. */
internal object Um980ReliabilityProfiles {
    private data class Variant(val key: String, val label: String, val adrThreshold: Int, val elevationMask: Int)

    fun commands(baseline: String): List<CommandProfile> = listOf(
        Variant("recommended", "Recommended", 3, 10),
        Variant("max-5", "Max-5", 4, 5),
        Variant("max-15", "Max-15", 4, 15),
    ).map { variant ->
        CommandProfile(
            id = "um980-binary-reliability-${variant.key}",
            name = "UM980 binary RTK+PPP ${variant.label}",
            receiverFamily = "um980-n4",
            runtimeScript = baseline
                .replace("CONFIG RTK TIMEOUT 120\nCONFIG RTK RELIABILITY 3 3",
                    "CONFIG RTK RELIABILITY 4 ${variant.adrThreshold}\nCONFIG RTK CN0THD 1\n" +
                        "CONFIG RTK MMPL 1\nCONFIG RTK TIMEOUT 5")
                .replace("CONFIG PPP CONVERGE 15 30",
                    "CONFIG PPP CONVERGE 15 30\nCONFIG ANTIJAM AUTO\nCONFIG PVTALG MULTI\nMASK ${variant.elevationMask}")
                .replace("ADRNAVB COM1 1", "SPPNAVB COM1 1\nADRNAVB COM1 1"),
            satelliteTelemetry = SatelliteTelemetryCapability.UM980_BINARY,
            isProtected = true,
        )
    }
}
