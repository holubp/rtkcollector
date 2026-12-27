package org.rtkcollector.app.profile

import java.util.UUID
import org.json.JSONObject

internal data class StationKey(val casterId: String, val mountpoint: String) {
    init {
        require(casterId.isNotBlank()) { "A station must have an owning caster." }
        require(mountpoint.length in 1..100 && mountpoint.none { it !in '!'..'~' || it in "/?#" }) {
            "Invalid NTRIP station name."
        }
    }

    companion object {
        fun of(source: NtripMountpointProfile): StationKey =
            StationKey(source.casterProfileId, source.mountpoint.trim().removePrefix("/"))
    }
}

internal data class CorrectionChoice(
    val key: StationKey,
    val savedId: String?,
    val source: NtripMountpointProfile,
) {
    init {
        source.validate()
        require(key == StationKey.of(source)) { "Source identity does not match its caster and mountpoint." }
        require(savedId == null || savedId == source.id) { "Saved source identity does not match." }
        if (savedId == null) {
            require(!source.isProtected && source.id.startsWith("temporary-source-") &&
                runCatching { UUID.fromString(source.id.removePrefix("temporary-source-")) }.isSuccess) {
                "Temporary sources must have a separate, non-profile identity."
            }
            require(source.ggaUploadPolicy.isBlank() && source.expectedFormat == "RTCM3" && !source.remoteBaseRawAvailable &&
                (source.baseLatDeg == null) == (source.baseLonDeg == null)) {
                "Temporary stations require RTCM3 without GGA and a complete coordinate pair, if known."
            }
        }
    }

    fun temporaryJson(): JSONObject {
        require(savedId == null) { "Saved choices must be serialized by profile ID." }
        return source.toJson()
    }

    fun remapCaster(casterId: String): CorrectionChoice {
        require(savedId == null) { "Saved choices are remapped through profile references." }
        val moved = source.copy(casterProfileId = casterId)
        return CorrectionChoice(StationKey.of(moved), null, moved)
    }

    companion object {
        fun saved(profile: NtripMountpointProfile): CorrectionChoice = CorrectionChoice(StationKey.of(profile), profile.id, profile)

        fun temporary(key: StationKey, latitude: Double?, longitude: Double?): CorrectionChoice {
            require((latitude == null) == (longitude == null)) { "Station coordinates must be supplied as a pair." }
            val source = NtripMountpointProfile(
                id = "temporary-source-${UUID.randomUUID()}", name = key.mountpoint, casterProfileId = key.casterId,
                mountpoint = key.mountpoint, baseLatDeg = latitude, baseLonDeg = longitude,
            )
            return CorrectionChoice(key, null, source)
        }

        fun temporaryFromJson(json: JSONObject): CorrectionChoice {
            val source = NtripMountpointProfile.fromJson(json)
            return CorrectionChoice(StationKey.of(source), null, source)
        }
    }
}

internal fun resolveChoice(choice: CorrectionChoice, caster: NtripCasterProfile, restrictionId: String?): NtripMountpointProfile {
    require(choice.key.casterId == caster.id) { "Selected source belongs to a different caster." }
    require(restrictionId == null || restrictionId == caster.id) { "The source does not match the fixed caster." }
    caster.validate()
    caster.toCore(allowInsecure = false)
    return choice.source
}

internal fun CorrectionChoice.matchesSavedPolicy(candidate: NtripMountpointProfile): Boolean {
    val candidateKey = runCatching { StationKey.of(candidate) }.getOrNull()
    return candidateKey == key && candidate.copy(id = source.id, name = source.name,
        mountpoint = source.mountpoint, isProtected = source.isProtected) == source
}

internal class StationSaveConflict(val savedIds: List<String>) :
    IllegalArgumentException("Saved profiles for this station differ or are ambiguous. Choose explicitly.")
