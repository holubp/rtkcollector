package org.rtkcollector.app.ui.profiles

import java.util.concurrent.CancellationException
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.operatorFailureCause
import org.rtkcollector.app.diagnostics.reportOperatorDecision
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.profile.effectiveCommandProfileRef
import org.rtkcollector.app.profile.effectiveNtripMountpointProfileRef
import org.rtkcollector.app.profile.effectiveStorageProfileRef
import org.rtkcollector.app.profile.storageValue
import org.rtkcollector.app.profile.withSettingsModificationMarker
import org.rtkcollector.core.correction.NtripTlsVerification
import org.rtkcollector.core.correction.NtripTransportMode

internal enum class ProfileCreation(val failure: DiagnosticCode, val errorMessage: String) {
    ADD(DiagnosticCode.PROFILE_ADD_FAILED, "Could not add the profile."),
    COPY(DiagnosticCode.PROFILE_COPY_FAILED, "Could not copy the profile."),
}

internal fun <T : Any> persistProfileCreation(
    action: ProfileCreation,
    report: (OperatorDiagnostic) -> Boolean,
    operation: () -> T?,
): T? {
    val created = try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        reportOperatorDecision(report, action.failure, DiagnosticSeverity.ERROR, operatorFailureCause(failure))
        return null
    }
    if (created == null) {
        reportOperatorDecision(report, action.failure, DiagnosticSeverity.WARNING, DiagnosticCause.ABSENT)
    }
    return created
}

enum class ProfileRowTone {
    DEFAULT,
    APPLIED,
    MODIFIED,
    WARNING,
}

data class ProfileListRow(
    val id: String,
    val name: String,
    val isProtected: Boolean,
    val hasLocalOverrides: Boolean,
    val isSelected: Boolean = false,
    val summary: String = "",
    val warningText: String? = null,
    val outsideFilter: Boolean = false,
    val distanceLabel: String? = null,
    val appliedChoicesLabel: String? = null,
    val hasFactoryResetBaseline: Boolean = false,
    val showFactoryBadge: Boolean = false,
) {
    val canResetFactorySettings: Boolean get() = isProtected && hasFactoryResetBaseline && hasLocalOverrides
    val displayName: String = name.withSettingsModificationMarker(hasLocalOverrides)
    val tone: ProfileRowTone
        get() = when {
            outsideFilter -> ProfileRowTone.WARNING
            hasLocalOverrides -> ProfileRowTone.MODIFIED
            isSelected -> ProfileRowTone.APPLIED
            else -> ProfileRowTone.DEFAULT
        }
    val displaySummary: String = if (outsideFilter) {
        listOf("Outside filter", summary).filter(String::isNotBlank).joinToString(" · ")
    } else {
        summary
    }
    val canEdit: Boolean = !isProtected
    val canViewDetails: Boolean = true
    val editActionLabel: String = if (isProtected) "View" else "Edit"
    val canRename: Boolean = !isProtected
    val canCopy: Boolean = true
    val canDelete: Boolean = !isProtected || canResetFactorySettings
    val hasWarning: Boolean get() = outsideFilter || !warningText.isNullOrBlank()
}

data class SettingsSetListState(
    val rows: List<ProfileListRow>,
) {
    companion object {
        private val factoryIds by lazy { RecordingSettingsSet.builtInDefaults().mapTo(hashSetOf()) { it.id } }

        fun from(settingsSets: List<RecordingSettingsSet>, selectedId: String): SettingsSetListState =
            SettingsSetListState(
                rows = settingsSets.map { set ->
                    ProfileListRow(
                        id = set.id,
                        name = set.name,
                        isProtected = set.isProtected,
                        hasLocalOverrides = set.hasLocalOverrides,
                        isSelected = set.id == selectedId,
                        summary = settingsSetSummary(set),
                        hasFactoryResetBaseline = set.isProtected && set.id in factoryIds,
                    )
                },
            )
    }
}

private fun settingsSetSummary(set: RecordingSettingsSet): String =
    listOf(
        set.workflowId,
        set.effectiveCommandProfileRef().name,
        set.overrides.ntripMountpoint?.mountpoint
            ?.takeIf(String::isNotBlank)
            ?: set.effectiveNtripMountpointProfileRef()?.name
            ?: "No NTRIP mountpoint",
        set.effectiveStorageProfileRef().name,
    ).joinToString(" · ")

data class EditableProfileField(
    val key: String,
    val label: String,
    val value: String,
    val multiline: Boolean = false,
    val secret: Boolean = false,
    val boolean: Boolean = false,
    val options: List<String> = emptyList(),
    val optionItems: List<EditableProfileOption> = options.map { EditableProfileOption(it, it) },
    val optionGroups: Map<String, List<EditableProfileOption>> = emptyMap(),
    val confirmedOptionGroups: Set<String> = emptySet(),
    val readOnly: Boolean = false,
    val readOnlyList: List<String> = emptyList(),
    val errorText: String? = null,
    val helperText: String? = null,
    val sourceUploadUsername: Boolean = false,
    val casterUploadSafety: Boolean = false,
    val danger: Boolean = false,
    val plaintextGgaUploadEnabled: Boolean = false,
    val hidden: Boolean = false,
    val hasSavedCredential: Boolean = false,
    val validationFinding: ProfileEditorFinding? = null,
) {
    val hasError: Boolean get() = !errorText.isNullOrBlank()
    val hasHelper: Boolean get() = !helperText.isNullOrBlank()
}

enum class ProfileEditorFinding {
    INVALID_MOUNTPOINT, SUSPECT_MOUNTPOINT, LEGACY_TRANSPORT_UNRESOLVED,
    INVALID_FIXED_RETRY_DELAY, INVALID_ADAPTIVE_RETRY_DELAY,
}

internal class ProfileEditorFindingTransitions {
    private var active = emptySet<ProfileEditorFinding>()

    fun accept(findings: Set<ProfileEditorFinding>, report: (ProfileEditorFinding) -> Unit) {
        val added = findings - active
        active = findings
        added.forEach { runCatching { report(it) } }
    }
}

fun ntripSecurityEditorFields(
    transportMode: NtripTransportMode,
    tlsVerification: NtripTlsVerification,
    unsafeTlsAcknowledged: Boolean,
    allowInsecure: Boolean,
    requiresTlsVerificationChoice: Boolean = false,
    ggaUploadEnabled: Boolean = false,
): List<EditableProfileField> = listOf(
    EditableProfileField(
        key = "transportMode",
        label = "Transport",
        value = transportMode.name,
        optionItems = listOf(
            EditableProfileOption(NtripTransportMode.TLS.name, "TLS"),
            EditableProfileOption(NtripTransportMode.PLAINTEXT.name, "Plaintext"),
        ),
        helperText = "TLS uses system trust and hostname verification.",
        plaintextGgaUploadEnabled = ggaUploadEnabled,
        danger = requiresTlsVerificationChoice,
    ),
    EditableProfileField(
        key = "tlsVerification",
        label = "TLS verification",
        value = tlsVerification.storageValue,
        readOnly = true,
        helperText = if (requiresTlsVerificationChoice) {
            "This legacy transport needs an explicit choice. Choose TLS or Plaintext above before connecting."
        } else {
            "TLS always validates the certificate and hostname."
        },
        danger = requiresTlsVerificationChoice,
    ),
)

fun updatedNtripSecurityEditorValues(
    values: Map<String, String>,
    key: String,
    value: String,
): Map<String, String> {
    var updated = values + (key to value)
    if (key == "transportMode") {
        updated += "tlsVerification" to NtripTlsVerification.SystemTrust.storageValue
        updated += "requiresTlsVerificationChoice" to "false"
    }
    if (key in setOf("host", "port", "transportMode", "tlsVerification")) {
        updated += "unsafeTlsAcknowledged" to "false"
    }
    if (key == "tlsVerification" && value == NtripTlsVerification.SystemTrust.storageValue) {
        updated += "requiresTlsVerificationChoice" to "false"
    }
    return updated
}

fun EditableProfileField.withRuntimeProfileValidation(values: Map<String, String>): EditableProfileField {
    val currentValue = values[key] ?: value
    return when (key) {
        "transportMode" -> copy(
            value = if (values["requiresTlsVerificationChoice"] == "true") "" else currentValue,
            helperText = when {
                values["requiresTlsVerificationChoice"] == "true" ->
                    "Choose TLS or Plaintext and save before connecting. The legacy transport is not active."
                currentValue == NtripTransportMode.PLAINTEXT.name && plaintextGgaUploadEnabled ->
                    "\u26A0 Plaintext \u2014 credentials and GGA position are sent unencrypted."
                currentValue == NtripTransportMode.PLAINTEXT.name ->
                    "\u26A0 Plaintext \u2014 NTRIP username/password are sent unencrypted."
                else -> "TLS uses system trust and hostname verification."
            },
            validationFinding = ProfileEditorFinding.LEGACY_TRANSPORT_UNRESOLVED
                .takeIf { values["requiresTlsVerificationChoice"] == "true" },
        )
        "mountpoint" -> withRuntimeMountpointValidation(values, currentValue)
        "fixedReconnectDelaySeconds", "adaptiveInitialDelaySeconds" -> {
            val invalid = currentValue.isNotBlank() && currentValue.trim().toIntOrNull()?.let { it < 10 } != false
            copy(value = currentValue, errorText = "Enter a delay of at least 10 seconds.".takeIf { invalid },
                validationFinding = if (!invalid) null else if (key == "fixedReconnectDelaySeconds")
                    ProfileEditorFinding.INVALID_FIXED_RETRY_DELAY else ProfileEditorFinding.INVALID_ADAPTIVE_RETRY_DELAY)
        }
        "username" -> if (sourceUploadUsername) {
            withRuntimeSourceUploadUsernameState(values, currentValue)
        } else {
            copy(value = currentValue)
        }
        "safetyRulesEnabled" -> if (casterUploadSafety) {
            withRuntimeCasterUploadSafetyState(values, currentValue)
        } else {
            copy(value = currentValue)
        }
        "tlsVerification" -> copy(
            value = currentValue,
            hidden = hidden || (values["transportMode"] == NtripTransportMode.PLAINTEXT.name &&
                values["requiresTlsVerificationChoice"] != "true"),
        )
        else -> copy(value = currentValue)
    }
}

fun canSaveProfileEditor(fields: List<EditableProfileField>): Boolean =
    fields.none { it.hasError }

private fun EditableProfileField.withRuntimeMountpointValidation(
    values: Map<String, String>,
    currentValue: String,
): EditableProfileField {
    val selectedCasterId = values["casterProfileId"].orEmpty()
    val runtimeOptions = optionGroups[selectedCasterId] ?: optionItems
    val knownMountpoints = runtimeOptions.map { it.value }.filter(String::isNotBlank)
    val runtimeError = if (currentValue.isNotBlank() && selectedCasterId.isNotBlank() &&
        runCatching { StationKey(selectedCasterId, currentValue.trim().removePrefix("/")) }.isFailure
    ) "Enter a valid NTRIP mountpoint name." else null
    val listingAbsent = selectedCasterId in confirmedOptionGroups && currentValue.isNotBlank() &&
        currentValue.trim().removePrefix("/") !in knownMountpoints
    val advice = when {
        currentValue.isBlank() || runtimeError != null -> null
        selectedCasterId !in confirmedOptionGroups -> "No current sourcetable. Refresh to check this mountpoint."
        listingAbsent ->
            "Not listed in the last table for this caster. You can refresh or keep this name."
        else -> null
    }
    return copy(value = currentValue, optionItems = runtimeOptions, errorText = runtimeError, helperText = advice,
        validationFinding = when {
            runtimeError != null -> ProfileEditorFinding.INVALID_MOUNTPOINT
            listingAbsent -> ProfileEditorFinding.SUSPECT_MOUNTPOINT
            else -> null
        })
}

private fun EditableProfileField.withRuntimeSourceUploadUsernameState(
    values: Map<String, String>,
    currentValue: String,
): EditableProfileField {
    val protocolPolicy = values["protocolPolicy"].orEmpty()
    return if (protocolPolicy == "NTRIP_V1_ONLY") {
        copy(
            label = "Username (not used for NTRIP v1 source upload)",
            value = currentValue,
            readOnly = true,
            helperText = "Retained for switching back to v2; not sent in the v1 SOURCE request.",
        )
    } else {
        copy(
            label = "Username",
            value = currentValue,
            readOnly = false,
            helperText = null,
        )
    }
}

private fun EditableProfileField.withRuntimeCasterUploadSafetyState(
    values: Map<String, String>,
    currentValue: String,
): EditableProfileField {
    val host = values["host"].orEmpty()
    return if (host.isRtk2goUploadHost()) {
        copy(
            label = "RTK2go safety rules (required for RTK2go)",
            value = "true",
            readOnly = true,
            helperText = "Safety rules are enforced for RTK2go hosts.",
        )
    } else {
        copy(
            label = "RTK2go safety rules",
            value = currentValue,
            readOnly = false,
            helperText = null,
        )
    }
}

private fun String.isRtk2goUploadHost(): Boolean =
    trim().lowercase() in setOf("rtk2go.com", "www.rtk2go.com")

private const val EUREF_HOST = "euref-ip.net"

// This is an editor preset, not a stored account or an endpoint override.
internal fun eurefExample(values: Map<String, String>): Map<String, String>? {
    if ("clearPassword" in values || !values["host"].isNullOrBlank() ||
        !values["username"].isNullOrEmpty() || !values["password"].isNullOrEmpty()) return null
    val name = values["name"]?.takeUnless { it.isBlank() || it == "NTRIP caster" || it == "New NTRIP caster" }
    return updatedNtripSecurityEditorValues(values, "transportMode", NtripTransportMode.TLS.name) +
        mapOf("name" to (name ?: "EUREF-IP"), "host" to EUREF_HOST, "port" to "443",
            "protocolPolicy" to "NTRIP_V2_PREFERRED_WITH_COMPATIBILITY")
}

internal fun needsEurefCredentials(values: Map<String, String>): Boolean =
    values["host"]?.trim()?.equals(EUREF_HOST, ignoreCase = true) == true &&
        (values["username"].isNullOrBlank() || values["password"].isNullOrBlank())

data class ProfileEditorData(
    val title: String,
    val fields: List<EditableProfileField>,
    val readOnly: Boolean = false,
    val warningText: String? = null,
    val offerEurefExample: Boolean = false,
)

data class ProfileEditorAction(
    val label: String,
    val onClick: () -> Unit,
    val onClickWithValues: ((Map<String, String>) -> Unit)? = null,
    val destructive: Boolean = false,
    val warningTitle: String? = null,
    val warningBody: String? = null,
    val confirmLabel: String = label,
)

data class EditableProfileOption(
    val value: String,
    val label: String,
    val enabled: Boolean = true,
    val disabledExplanation: String? = null,
    val factoryProfile: Boolean = false,
)
