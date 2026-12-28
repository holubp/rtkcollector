package org.rtkcollector.app.ui.profiles

import java.util.UUID
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.NtripCasterUploadProfile
import org.rtkcollector.core.correction.NtripEndpoint

internal fun casterDiscoveryOnlyEdit(fields: List<EditableProfileField>, submitted: Map<String, String>): Boolean? {
    val key = "includeInAllCasters"
    val baseline = profileEditorSubmissionValues(fields, fields.associate { it.key to it.value })
    val choice = submitted[key]?.toBooleanStrictOrNull() ?: return null
    return choice.takeIf {
        baseline[key]?.toBooleanStrictOrNull() == !choice && submitted - key == baseline - key
    }
}

internal fun credentialEditorFields(label: String, hasSaved: Boolean): List<EditableProfileField> = buildList {
    add(EditableProfileField("password", if (hasSaved) "Replacement ${label.lowercase()}" else label, "",
        secret = true, hasSavedCredential = hasSaved, helperText = if (hasSaved)
            "Leave blank to keep the saved password for this destination. You can enter a replacement or clear it."
            else null))
    if (hasSaved) add(EditableProfileField("clearPassword", "Clear saved password", "false", boolean = true))
}

internal fun sameCredentialOwner(values: Map<String, String>, host: String, port: Int, username: String,
    transport: String): Boolean {
    val candidate = values["host"].orEmpty().trim()
    if (values["port"]?.trim()?.toIntOrNull() != port || values["username"].orEmpty().trim() != username ||
        values["transportMode"] != transport) return false
    // Unicode case folding can equate two different IDNA names. Use the socket's actual DNS identity.
    return candidate == host || runCatching {
        NtripEndpoint.parse(candidate, port).host == NtripEndpoint.parse(host, port).host
    }.getOrDefault(false)
}

/** Null retains the binding; an empty string explicitly detaches it. Never prefill decrypted text. */
internal fun credentialSubmission(values: Map<String, String>, host: String, port: Int, username: String,
    transport: String): String? {
    val typed = values["password"].orEmpty()
    if (values["clearPassword"] == "true") {
        require(typed.isEmpty()) { "Either clear the saved password or enter a replacement, not both." }
        return ""
    }
    if (typed.isNotEmpty()) return typed
    if (sameCredentialOwner(values, host, port, username, transport)) return null
    require("clearPassword" !in values) { "Server, account or transport changed. Re-enter or clear the saved password." }
    return ""
}

fun stageNtripCredentialEdit(
    owner: NtripCasterProfile,
    submittedPassword: String?,
    savePassword: (String, String) -> Unit,
): NtripCasterProfile {
    owner.validate()
    if (submittedPassword == null) return owner
    val updated = owner.copy(secretId = "ntrip-edit-${UUID.randomUUID()}").also(NtripCasterProfile::validate)
    stagePassword(updated.secretId, submittedPassword, savePassword)
    return updated
}

fun stageNtripCredentialEdit(
    owner: NtripCasterUploadProfile,
    submittedPassword: String?,
    savePassword: (String, String) -> Unit,
): NtripCasterUploadProfile {
    owner.validate()
    if (submittedPassword == null) return owner
    val updated = owner.copy(secretId = "ntrip-upload-edit-${UUID.randomUUID()}").also(NtripCasterUploadProfile::validate)
    stagePassword(updated.secretId, submittedPassword, savePassword)
    return updated
}

// A failed profile publication leaves its previous secret binding authoritative.
private fun stagePassword(id: String, password: String, save: (String, String) -> Unit) {
    if (password.isEmpty()) return // The fresh binding has no entry. Do not mark missing credentials repaired.
    try {
        save(id, password)
    } catch (_: Exception) {
        throw IllegalStateException("Credentials could not be saved.")
    }
}
