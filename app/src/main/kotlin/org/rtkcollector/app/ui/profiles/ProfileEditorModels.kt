package org.rtkcollector.app.ui.profiles

const val RefreshNtripCasterMountpointsLabel = "Refresh mountpoints from caster"
const val SuspectInvalidMountpointWarning = "Not listed in the last table for this caster"

/** Preserve command and credential bytes while normalizing ordinary scalar input. */
fun profileEditorSubmissionValues(
    fields: List<EditableProfileField>,
    values: Map<String, String>,
): Map<String, String> {
    val verbatimKeys = setOf("initScript", "runtimeScript", "shutdownScript") +
        fields.filter { it.secret }.map { it.key }
    return values.mapValues { (key, value) -> if (key in verbatimKeys) value else value.trim() }
}

data class NtripMountpointEditorState(
    val mountpointText: String = "",
    val availableMountpoints: List<String> = emptyList(),
) {
    fun withFetchedMountpoints(mountpoints: List<String>): NtripMountpointEditorState =
        copy(availableMountpoints = mountpoints.filter(String::isNotBlank).distinct())

    fun selectMountpoint(mountpoint: String): NtripMountpointEditorState {
        require(mountpoint.isNotBlank()) { "Selected mountpoint must not be blank." }
        require(availableMountpoints.isEmpty() || mountpoint in availableMountpoints) {
            "Selected mountpoint is not in the fetched list."
        }
        return copy(mountpointText = mountpoint)
    }
}

const val PersistentReceiverWriteLabel = "Write init config persistently to device"
const val PersistentReceiverWriteWarningTitle = "Write receiver configuration?"
const val PersistentReceiverWriteWarningBody =
    "This sends the current init script and SAVECONFIG to the receiver. " +
        "If recording is active, it uses the active recording connection and records the transmitted commands. " +
        "It writes receiver non-volatile memory and can affect other apps, tools and future receiver sessions until manually changed again."

fun persistentReceiverWriteAction(
    onClick: () -> Unit = {},
    onClickWithValues: ((Map<String, String>) -> Unit)? = null,
): ProfileEditorAction =
    ProfileEditorAction(
        label = PersistentReceiverWriteLabel,
        onClick = onClick,
        onClickWithValues = onClickWithValues,
        warningTitle = PersistentReceiverWriteWarningTitle,
        warningBody = PersistentReceiverWriteWarningBody,
        confirmLabel = "Write persistently",
    )

fun persistentBaudWriteAction(
    initialBaud: Int,
    targetBaud: Int,
    usbDeviceLabel: String,
    onClick: () -> Unit = {},
    onClickWithValues: ((Map<String, String>) -> Unit)? = null,
): ProfileEditorAction =
    ProfileEditorAction(
        label = "Write target baud persistently to device",
        onClick = onClick,
        onClickWithValues = onClickWithValues,
        warningTitle = "Write receiver baud persistently?",
        warningBody = "This opens the selected UM980 receiver at initial baud $initialBaud, " +
            "writes target baud $targetBaud for $usbDeviceLabel, then sends SAVECONFIG. " +
            "After success, future connections and power cycles may need baud $targetBaud.",
        confirmLabel = "Write persistently",
    )
