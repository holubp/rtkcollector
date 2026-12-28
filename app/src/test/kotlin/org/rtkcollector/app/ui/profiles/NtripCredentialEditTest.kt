package org.rtkcollector.app.ui.profiles

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.NtripCasterUploadProfile
import org.rtkcollector.app.profile.CasterCredentialReuse
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.core.correction.NtripTransportMode

class NtripCredentialEditTest {
    @Test fun `reuse binds exact new destination and both old revisions`() {
        val old = NtripCasterProfile("c", "Caster", host = "old.invalid", port = 443, username = "alice")
        val new = old.copy(host = "NEW.invalid", port = 2101, transportMode = NtripTransportMode.PLAINTEXT)
        val revision = CasterRevision(old.id, 3, "credential-one")
        val consent = requireNotNull(CasterCredentialReuse.propose(revision, old, new))
        assertTrue(consent.allows(revision, old, new.copy(host = "new.invalid")))
        assertFalse(consent.allows(revision.copy(credentialRevision = "rotated"), old, new))
        assertFalse(consent.allows(revision.copy(revision = 4), old, new))
        assertFalse(consent.allows(revision, old, new.copy(port = 2102)))
        assertFalse(consent.allows(revision, old, new.copy(protocolPolicy = "NTRIP_V1_ONLY")))
        assertNull(CasterCredentialReuse.propose(revision, old, new.copy(username = "bob")))
        assertNull(CasterCredentialReuse.propose(revision, old, new.copy(usernameOnly = true)))
        assertNull(CasterCredentialReuse.propose(revision, old, new.copy(id = "other")))
        assertNull(CasterCredentialReuse.propose(revision, old, old.copy(host = "OLD.invalid")))
    }

    @Test fun `caster exclusion alone bypasses shared configuration publication`() {
        val fields = listOf(
            EditableProfileField("includeInAllCasters", "Include", "true", boolean = true),
            EditableProfileField("name", "Name", "Mirror"),
            EditableProfileField("host", "Host", "mirror.invalid"),
            EditableProfileField("requiresTlsVerificationChoice", "", "true", hidden = true),
            EditableProfileField("password", "Replacement", "", secret = true),
        )
        val existing = fields.associate { it.key to it.value }
        val excluded = existing + ("includeInAllCasters" to "false")
        assertEquals(false, casterDiscoveryOnlyEdit(fields, excluded))
        assertNull(casterDiscoveryOnlyEdit(fields, existing))
        assertNull(casterDiscoveryOnlyEdit(fields, excluded + ("name" to "Renamed")))
        assertNull(casterDiscoveryOnlyEdit(fields, excluded + ("requiresTlsVerificationChoice" to "false")))
        assertNull(casterDiscoveryOnlyEdit(fields, excluded + ("password" to " ")))
    }

    @Test fun `EUREF draft uses TLS without inheriting credentials or a mountpoint`() {
        val blank = mapOf("host" to "", "port" to "2101", "transportMode" to "PLAINTEXT",
            "username" to "", "password" to "", "name" to "New NTRIP caster")
        val draft = requireNotNull(eurefExample(blank))
        assertEquals("euref-ip.net", draft["host"])
        assertEquals("443", draft["port"])
        assertEquals("TLS", draft["transportMode"])
        assertEquals("", draft["username"])
        assertEquals("", draft["password"])
        assertFalse(draft.containsKey("mountpoint"))
        assertTrue(needsEurefCredentials(draft))
        assertTrue(needsEurefCredentials(draft + ("username" to "an-account")))
        assertFalse(needsEurefCredentials(draft + mapOf("username" to "an-account", "password" to "entered")))
        for (existing in listOf("username" to "old", "password" to "typed", "host" to "other",
            "clearPassword" to "false")) assertNull(eurefExample(blank + existing))
    }

    @Test fun `save and refresh compare canonical authorities not Unicode case folding`() {
        val values = mapOf("host" to "\u0131.example", "port" to "443", "username" to "alice",
            "transportMode" to "TLS", "clearPassword" to "false")
        assertFalse(sameCredentialOwner(values, "i.example", 443, "alice", "TLS"))
        assertThrows(IllegalArgumentException::class.java) {
            credentialSubmission(values, "i.example", 443, "alice", "TLS")
        }
        assertTrue(sameCredentialOwner(values + ("host" to "I.EXAMPLE"), "i.example", 443, "alice", "TLS"))
    }

    @Test fun `saved password cannot silently follow another host port username or transport`() {
        val form = mapOf("host" to "GNSS.invalid", "port" to "443", "username" to "alice",
            "transportMode" to "TLS", "password" to "", "clearPassword" to "false")
        fun edit(values: Map<String, String>) = credentialSubmission(values, "gnss.invalid", 443, "alice", "TLS")
        assertNull(edit(form))
        for (change in listOf("host" to "other.invalid", "port" to "2101", "username" to "bob",
            "transportMode" to "PLAINTEXT")) {
            assertThrows(IllegalArgumentException::class.java) { edit(form + change) }
            assertEquals(" replacement ", edit(form + change + ("password" to " replacement ")))
            assertEquals("", edit(form + change + ("clearPassword" to "true")))
            assertEquals("", edit((form - "clearPassword") + change))
        }
        assertThrows(IllegalArgumentException::class.java) {
            edit(form + mapOf("clearPassword" to "true", "password" to "ambiguous"))
        }
        val fields = credentialEditorFields("Source password", true)
        assertTrue(fields.single { it.secret }.value.isEmpty())
        assertTrue(fields.single { it.boolean }.key == "clearPassword")
    }

    @Test fun `invalid correction owner does not touch secret storage`() {
        var writes = 0
        assertThrows(IllegalArgumentException::class.java) {
            stageNtripCredentialEdit(NtripCasterProfile("c", "Caster", port = 0), "new", { _, _ -> writes++ })
        }
        assertEquals(0, writes)
    }

    @Test fun `invalid upload owner does not touch secret storage`() {
        var writes = 0
        assertThrows(IllegalArgumentException::class.java) {
            stageNtripCredentialEdit(NtripCasterUploadProfile("u", "Upload", port = 0), "new", { _, _ -> writes++ })
        }
        assertEquals(0, writes)
    }

    @Test fun `edited password is staged without overwriting committed binding`() {
        val secrets = mutableMapOf("committed" to "old")
        val previous = NtripCasterProfile("c", "Caster", secretId = "committed")
        val changed = stageNtripCredentialEdit(previous, "new", { id, value -> secrets[id] = value })
        assertNotEquals(previous.secretId, changed.secretId)
        assertEquals("old", secrets[previous.secretId])
        assertEquals("new", secrets[changed.secretId])
        assertEquals(previous.copy(secretId = changed.secretId), changed)
    }

    @Test fun `omitted password preserves upload owner and explicit binding`() {
        val previous = NtripCasterUploadProfile("u", "Upload", secretId = "custom-binding")
        val changed = stageNtripCredentialEdit(previous, null, { _, _ -> fail<Unit>("Unexpected secret write") })
        assertEquals(previous, changed)
    }
}
