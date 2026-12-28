package org.rtkcollector.app.profile

import org.rtkcollector.core.correction.NtripEndpoint
import org.rtkcollector.core.correction.NtripTransportMode

private data class CorrectionCredentialEndpoint(
    val endpoint: NtripEndpoint,
    val transport: NtripTransportMode,
    val account: String,
    val protocol: String,
    val usernameOnly: Boolean,
)

/** In-memory consent for one change to a committed correction caster. Carries no password. */
internal class CasterCredentialReuse private constructor(
    private val revision: CasterRevision,
    private val previous: CorrectionCredentialEndpoint,
    private val destination: CorrectionCredentialEndpoint,
) {
    val oldAddress: String get() = "${previous.endpoint.hostHeader} (${previous.transport.label()})"
    val newAddress: String get() = "${destination.endpoint.hostHeader} (${destination.transport.label()})"
    val account: String get() = destination.account
    val plaintext: Boolean get() = destination.transport == NtripTransportMode.PLAINTEXT

    fun allows(expected: CasterRevision, old: NtripCasterProfile, new: NtripCasterProfile): Boolean =
        expected == revision && old.id == revision.casterId && new.id == revision.casterId &&
            old.destination() == previous && new.destination() == destination

    override fun toString(): String = "CasterCredentialReuse(redacted)"

    companion object {
        fun propose(expected: CasterRevision, old: NtripCasterProfile, new: NtripCasterProfile): CasterCredentialReuse? {
            if (old.id != expected.casterId || old.id != new.id || old.isProtected ||
                old.username.isBlank() || old.username != new.username || old.usernameOnly || new.usernameOnly
            ) return null
            val previous = old.destination() ?: return null
            val destination = new.destination() ?: return null
            if (previous.endpoint == destination.endpoint && previous.transport == destination.transport) return null
            return CasterCredentialReuse(expected, previous, destination)
        }
    }
}

private fun NtripCasterProfile.destination(): CorrectionCredentialEndpoint? = runCatching {
    CorrectionCredentialEndpoint(NtripEndpoint.parse(host, port), transportMode, username, protocolPolicy, usernameOnly)
}.getOrNull()

internal fun NtripCasterProfile.hasSamePasswordDestination(other: NtripCasterProfile): Boolean =
    username == other.username && transportMode == other.transportMode && port == other.port &&
        (host == other.host || destination()?.endpoint?.let { it == other.destination()?.endpoint } == true)

private fun NtripTransportMode.label(): String = when (this) {
    NtripTransportMode.TLS -> "TLS"
    NtripTransportMode.PLAINTEXT -> "Plaintext"
}
