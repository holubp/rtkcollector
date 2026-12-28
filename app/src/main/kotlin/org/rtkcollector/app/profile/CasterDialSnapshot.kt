package org.rtkcollector.app.profile

import org.rtkcollector.core.correction.NtripCredentials
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.NtripProtocolVersion
import org.rtkcollector.core.correction.NtripSourcetableRequest
import org.rtkcollector.core.correction.JavaNtripSocketConnector
import org.rtkcollector.core.correction.NtripSocket
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripSourcetableClient
import org.rtkcollector.core.correction.NtripRequest
import org.rtkcollector.core.correction.SourcetableException
import org.rtkcollector.core.correction.SourcetableFailureKind
import org.rtkcollector.core.correction.SourcetableFailureStage

data class CasterRevision(val casterId: String, val revision: Long, val credentialRevision: String? = null) {
    init { require(casterId.isNotBlank() && revision >= 0L) }
}

internal class CasterDialUnavailable(val userMessage: String) : IllegalStateException(userMessage)

/** Authentication uses only this committed owner snapshot, never a later lookup by ID. */
internal class CasterDialSnapshot(
    val key: CasterRevision,
    val displayName: String,
    val endpoint: NtripEndpointSecurityPolicy,
    val protocolPolicy: String,
    private val credentials: NtripCredentials?,
) {
    fun request(): NtripSourcetableRequest = NtripSourcetableRequest(
        policy = endpoint,
        credentials = credentials,
        protocolVersion = if (protocolPolicy == "NTRIP_V1_ONLY") NtripProtocolVersion.NTRIP_V1 else NtripProtocolVersion.NTRIP_V2,
    )

    fun correctionRequest(mountpoint: String, userAgent: String): NtripRequest = NtripRequest(
        policy = endpoint,
        mountpoint = StationKey(key.casterId, mountpoint.trim().removePrefix("/")).mountpoint,
        credentials = credentials,
        userAgent = userAgent,
        protocolVersion = if (protocolPolicy == "NTRIP_V1_ONLY") NtripProtocolVersion.NTRIP_V1 else NtripProtocolVersion.NTRIP_V2,
    )

    fun matches(config: ActiveNtripConfig): Boolean = config.casterProfileId == key.casterId &&
        config.toCore(allowInsecure = false) == endpoint &&
        config.protocolPolicy == protocolPolicy &&
        config.username == credentials?.username.orEmpty() &&
        (credentials == null || config.password.orEmpty() == credentials.password)

    fun client(
        stillCurrent: () -> Boolean,
        connector: NtripSocketConnector = JavaNtripSocketConnector(),
    ): NtripSourcetableClient {
        return NtripSourcetableClient(request(), object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                fun requireCurrent() {
                    if (!stillCurrent()) throw SourcetableException(
                        SourcetableFailureKind.STALE_OWNER, SourcetableFailureStage.CONNECT,
                    )
                }
                requireCurrent()
                val socket = connector.connect(policy)
                try {
                    requireCurrent()
                    return socket
                } catch (failure: Exception) {
                    runCatching { socket.close() }
                    throw failure
                }
            }
        })
    }

    override fun toString(): String = "CasterDialSnapshot(redacted)"
}

internal fun casterRevisionsAfterChange(
    revisions: Map<String, Long>,
    before: List<NtripCasterProfile>,
    after: List<NtripCasterProfile>,
    force: Set<String> = emptySet(),
): Map<String, Long> {
    val prior = before.associateBy { it.id }
    val updated = after.associateBy { it.id }
    return revisions.toMutableMap().apply {
        (prior.keys + updated.keys).forEach { id ->
            if (id in force || prior[id]?.dialIdentity() != updated[id]?.dialIdentity()) {
                put(id, Math.addExact(this[id] ?: 0L, 1L))
            }
        }
    }
}

private fun NtripCasterProfile.dialIdentity(): NtripCasterProfile =
    copy(name = "", sourcetableMountpoints = emptyList(), isProtected = false, includeInAllCasters = true)
