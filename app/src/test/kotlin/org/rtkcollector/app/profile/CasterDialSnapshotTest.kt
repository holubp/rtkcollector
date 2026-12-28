package org.rtkcollector.app.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.correction.NtripCredentials
import org.rtkcollector.core.correction.NtripProtocolVersion
import org.rtkcollector.core.correction.NtripTransportMode
import org.rtkcollector.core.correction.NtripSocket
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.SourcetableException
import org.rtkcollector.core.correction.SourcetableFailureKind
import org.rtkcollector.core.correction.SourcetableFailureStage

class CasterDialSnapshotTest {
    @Test
    fun `owner change while opening closes the socket without writing authorization`() {
        val caster = NtripCasterProfile("owner", "Caster", "caster.invalid")
        val snapshot = CasterDialSnapshot(CasterRevision(caster.id, 0), caster.name,
            caster.toCore(false), caster.protocolPolicy, NtripCredentials("tester", "fixture-password"))
        var current = true
        var closed = false
        val connector = object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                current = false
                return object : NtripSocket {
                    override val input: java.io.InputStream get() = error("Stale socket must not be read")
                    override val output: java.io.OutputStream get() = error("Stale socket must not be written")
                    override fun close() { closed = true }
                }
            }
        }
        val error = assertThrows(SourcetableException::class.java) {
            snapshot.client({ current }, connector).fetch()
        }
        assertEquals(SourcetableFailureKind.STALE_OWNER, error.kind)
        assertEquals(SourcetableFailureStage.CONNECT, error.stage)
        assertTrue(closed)
    }

    @Test
    fun `a reparsed committed start config must bind without accepting another owner or transport`() {
        val caster = NtripCasterProfile("owner", "Caster", "Caster.Example", 443, "user", "secret-ref")
        val source = NtripMountpointProfile("source", "Source", caster.id, "BASE")
        val credentials = NtripCredentials("user", "sentinel-password")
        val snapshot = CasterDialSnapshot(CasterRevision(caster.id, 0), caster.name,
            caster.toCore(false), caster.protocolPolicy, credentials)
        val config = ActiveNtripConfig.fromProfiles(caster, source) { credentials.password }
        assertTrue(snapshot.matches(config))
        assertTrue(snapshot.matches(config.copy(host = "caster.example")))
        for (different in listOf(
            config.copy(casterProfileId = "different-owner"),
            config.copy(host = "other.example"),
            config.copy(port = 2101),
            config.copy(transportMode = NtripTransportMode.PLAINTEXT),
            config.copy(protocolPolicy = "NTRIP_V1_ONLY"),
            config.copy(username = "other-user"),
            config.copy(password = "rotated-password"),
        )) assertFalse(snapshot.matches(different))
    }

    @Test
    fun `endpoint account transport protocol binding and deletion each retire the earlier caster revision`() {
        val owner = NtripCasterProfile("owner", "Original", host = "first.example.invalid", username = "old", secretId = "old")
        val original = mapOf(owner.id to 9L)
        val changes = listOf(
            owner.copy(host = "second.example.invalid"),
            owner.copy(username = "new"),
            owner.copy(port = 2102),
            owner.copy(secretId = "new"),
            owner.copy(transportMode = NtripTransportMode.PLAINTEXT),
            owner.copy(protocolPolicy = "NTRIP_V1_ONLY"),
        ).filterNot { it == owner }
        changes.forEach { change ->
            assertEquals(10L, casterRevisionsAfterChange(original, listOf(owner), listOf(change))[owner.id])
        }
        val deleted = casterRevisionsAfterChange(original, listOf(owner), emptyList())
        assertEquals(10L, deleted.getValue(owner.id))
        assertEquals(11L, casterRevisionsAfterChange(deleted, emptyList(), listOf(owner)).getValue(owner.id))
        assertEquals(original, casterRevisionsAfterChange(original, listOf(owner),
            listOf(owner.copy(name = "Display only", sourcetableMountpoints = listOf("MOUNT")))))
    }

    @Test
    fun `dial request carries only its captured credentials transport and protocol`() {
        val owner = NtripCasterProfile("owner", "Name", host = "first.example.invalid", port = 443, protocolPolicy = "NTRIP_V1_ONLY")
        val revision = CasterRevision(owner.id, 9L, "credential-version")
        val snapshot = CasterDialSnapshot(revision, owner.name, owner.toCore(false), owner.protocolPolicy,
            NtripCredentials("synthetic-user", "synthetic-password"))
        val request = snapshot.request()
        assertEquals(NtripProtocolVersion.NTRIP_V1, request.protocolVersion)
        assertEquals(NtripTransportMode.TLS, request.policy.transport)
        assertEquals(owner.host, request.host)
        assertEquals("synthetic-password", request.credentials?.password)
        assertTrue(request.render().startsWith("GET / HTTP/1.0"))
        assertFalse(snapshot.toString().contains("synthetic-password"))
        assertFalse(request.toString().contains("synthetic-password"))
    }
}
