package org.rtkcollector.app.diagnostics

import android.content.Context
import java.io.IOException

/** Fixed owner slots on notification workers, not message-, tag- or subscriber-based deduplication. */
internal class NotificationDiagnostics(private val report: (OperatorDiagnostic) -> Boolean) {
    private data class Failure(val scope: Long, val code: DiagnosticCode, val cause: DiagnosticCause)
    private val current = mutableMapOf<Int, Failure>()
    private val owner = OperatorDiagnosticOwner()
    private var sequence = 0L

    @Synchronized
    fun recovered(slot: Int) { current.remove(slot) }

    fun failed(slot: Int, scope: Long, code: DiagnosticCode, cause: DiagnosticCause,
        severity: DiagnosticSeverity = DiagnosticSeverity.ERROR) {
        val event = synchronized(this) {
            val failure = Failure(scope, code, cause)
            if (current.put(slot, failure) == failure) return
            owner.event(++sequence, code, severity, cause)
        }
        runCatching { report(event) }
    }

    fun <T> deliver(slot: Int, scope: Long, code: DiagnosticCode, block: () -> T): T = try {
        block().also { recovered(slot) }
    } catch (failure: Exception) {
        if (failure !is InterruptedException && failure !is java.util.concurrent.CancellationException) {
            failed(slot, scope, code, when (failure) {
                is SecurityException -> DiagnosticCause.PERMISSION
                is IOException -> DiagnosticCause.IO
                else -> DiagnosticCause.FAILED
            })
        }
        throw failure
    }

    companion object {
        fun forApp(context: Context): NotificationDiagnostics {
            val app = context.applicationContext
            val settings by lazy { DiagnosticsSettings(app) }
            val runtime by lazy {
                val store = DiagnosticsStore(app.filesDir, retentionProvider = { settings.retention })
                RuntimeDiagnostics(store, level = { settings.level }) { settings.runtimeLoggingEnabled }
            }
            return NotificationDiagnostics { runtime.report(it, DiagnosticLevel.VERBOSE) }
        }
    }
}
