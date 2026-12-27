package org.rtkcollector.app.profile

import org.rtkcollector.core.rtklib.RtklibSnapshot
import org.rtkcollector.receiver.ublox.UbloxScriptCompiler

internal data class RtklibStartValidation(
    val routePlan: String?,
    val validationSummary: String?,
    val errors: List<String>,
) {
    val valid: Boolean
        get() = errors.isEmpty()
}

internal object RtklibStartValidator {
    fun configuresM8tObservations(commands: List<String>): Boolean =
        configuresOutputs(commands, 0x0215, 0x0213)

    fun configuresM8tNavigation(commands: List<String>): Boolean = configuresOutputs(commands, 0x0107)

    private fun configuresOutputs(commands: List<String>, vararg required: Int): Boolean {
        val enabled = mutableMapOf<Int, Boolean>()
        val compiled = runCatching { UbloxScriptCompiler.compile(commands.joinToString("\n")) }.getOrNull()
            ?: return false
        for (command in compiled) {
            val payload = command.payload
            if (command.label == "UBX CFG-MSG") {
                val message = ((payload[6].toInt() and 0xFF) shl 8) or (payload[7].toInt() and 0xFF)
                enabled[message] = (9..11).any { payload[it].toInt() != 0 }
            }
        }
        return required.all { enabled[it] == true }
    }

    fun validateReceiverFrequency(receiverFamily: String, frequencyCount: Int) {
        require(frequencyCount in 1..3) { "RTKLIB frequency count must be 1, 2 or 3." }
        val family = receiverFamily.trim().lowercase()
        require(family !in setOf("ublox-m8t", "ublox-m8p", "ublox-m8p0", "ublox-m8p2") || frequencyCount == 1) {
            "u-blox M8T/M8P require single-frequency RTKLIB processing; select one frequency."
        }
    }

    fun validate(
        enabled: Boolean,
        receiverProfileId: String,
        commands: List<String>,
        ntripEnabled: Boolean,
        ntripConfigured: Boolean,
        outputNmea: Boolean,
        outputPos: Boolean,
    ): RtklibStartValidation {
        if (!enabled) {
            return RtklibStartValidation(
                routePlan = null,
                validationSummary = "RTKLIB disabled",
                errors = emptyList(),
            )
        }

        val errors = mutableListOf<String>()
        if (!ntripEnabled || !ntripConfigured) {
            errors += "RTKLIB real-time MVP requires NTRIP RTCM3 corrections."
        }
        if (!outputNmea && !outputPos) {
            errors += "RTKLIB real-time requires NMEA or POS output."
        }

        val roverRoute = roverRoute(receiverProfileId, commands)
        roverRoute.error?.let(errors::add)
        val correctionRoute = "correction=input_rtcm3(RTCM3)"
        val routePlan = "rover=${roverRoute.summary}; $correctionRoute; direction=FORWARD_ONLY"
        val validationSummary = if (errors.isEmpty()) {
            "valid; snapshot=${RtklibSnapshot.ID}"
        } else {
            "invalid: ${errors.joinToString("; ")}"
        }
        return RtklibStartValidation(
            routePlan = routePlan,
            validationSummary = validationSummary,
            errors = errors,
        )
    }

    private fun roverRoute(receiverProfileId: String, commands: List<String>): RoverRoute {
        val upperCommands = commands.map { it.trim().uppercase() }
        val hasObsvmcmpb = upperCommands.any { it.startsWith("OBSVMCMPB") }
        val hasObsvmb = upperCommands.any { it.startsWith("OBSVMB") }
        val isUblox = receiverProfileId.startsWith("ublox", ignoreCase = true)
        val isUm980 = receiverProfileId.startsWith("um980", ignoreCase = true) ||
            receiverProfileId.startsWith("unicore", ignoreCase = true)

        return when {
            isUblox -> RoverRoute("input_ubx(UBX_RXM_RAWX_SFRBX)")
            isUm980 && hasObsvmb -> RoverRoute("input_unicore(UNICORE_OBSVMB)")
            isUm980 && hasObsvmcmpb -> RoverRoute("converter:rtkcollector-obsvmcmp-shim(UNICORE_OBSVMCMPB)")
            isUm980 -> RoverRoute(
                summary = "not_configured(UNICORE_OBSVMB)",
                error = "UM980 RTKLIB real-time processing requires an OBSVMB command profile.",
            )
            else -> RoverRoute(
                summary = "unsupported($receiverProfileId)",
                error = "Receiver profile does not declare a supported RTKLIB rover input route.",
            )
        }
    }

    private data class RoverRoute(
        val summary: String,
        val error: String? = null,
    )
}
