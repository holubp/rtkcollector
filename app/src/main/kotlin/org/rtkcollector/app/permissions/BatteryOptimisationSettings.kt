package org.rtkcollector.app.permissions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.OperatorDiagnosticOwner

// The UI and background probe may observe the same restriction.
internal class BatteryRestrictionEvidence {
    private val owner = OperatorDiagnosticOwner()
    private var incident = 1L
    private var reported = false

    @Synchronized
    fun observe(exempt: Boolean?, report: (OperatorDiagnostic) -> Boolean) {
        when (exempt) {
            true -> if (reported) {
                incident++
                reported = false
            }
            false -> if (!reported) {
                reported = runCatching {
                    report(owner.event(incident, DiagnosticCode.BATTERY_OPTIMISATION_ACTIVE,
                        DiagnosticSeverity.WARNING, DiagnosticCause.PERMISSION))
                }.getOrDefault(false)
            }
            null -> Unit
        }
    }
}

internal val batteryRestrictionEvidence = BatteryRestrictionEvidence()

internal fun batteryOptimisationExemption(context: Context): Boolean? = runCatching {
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
}.getOrNull()

fun openBatteryOptimisationSettings(context: Context): Boolean =
    openBatteryOptimisationSettings { page ->
        val intent = when (page) {
            BatterySettingsPage.BATTERY_OPTIMISATION -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            BatterySettingsPage.APP_DETAILS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", context.packageName, null))
        }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
