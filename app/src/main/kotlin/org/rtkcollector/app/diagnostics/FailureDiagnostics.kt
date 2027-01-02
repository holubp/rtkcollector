package org.rtkcollector.app.diagnostics

import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

internal fun failureDiagnosticAttributes(error: Throwable, artifact: String? = null,
    operation: String? = null): Map<String, String> = buildMap {
    put("exceptionClass", safeFailureClass(error))
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    seen.add(error)
    val causes = mutableListOf<String>()
    var cause = error.cause
    while (cause != null && causes.size < 4 && seen.add(cause)) {
        causes += safeFailureClass(cause)
        cause = cause.cause
    }
    if (causes.isNotEmpty()) put("causeClasses", causes.joinToString(" -> ").take(256))
    val storage = error as? org.rtkcollector.core.capture.RawRecordingStorageException
    (artifact ?: storage?.artifact)?.takeIf(safeFailureArtifacts::contains)?.let { put("artifact", it) }
    (operation ?: storage?.operation)?.takeIf(safeFailureOperations::contains)?.let { put("operation", it) }
    val cleanup = failureCleanupIssues(error)
    val safeCleanup = cleanup.mapNotNull {
        if (it.artifact !in safeFailureArtifacts || it.operation !in safeFailureOperations) null
        else "${it.artifact}:${it.operation}:${it.exceptionClass.takeIf(safeFailureClassNames::contains) ?: "OtherFailure"}"
    }
    if (safeCleanup.isNotEmpty()) put("cleanupFailures", safeCleanup.joinToString("; ").take(256))
}

internal fun writerIssueDiagnosticAttributes(issue: org.rtkcollector.core.session.SessionWriterIssue):
    Map<String, String> = buildMap {
    issue.artifact.takeIf(safeFailureArtifacts::contains)?.let { put("artifact", it) }
    issue.operation?.takeIf(safeFailureOperations::contains)?.let { put("operation", it) }
    fun safeClass(name: String) = name.takeIf(safeFailureClassNames::contains) ?: "OtherFailure"
    issue.exceptionClass?.let { put("exceptionClass", safeClass(it)) }
    issue.causeClasses.take(4).joinToString(" -> ", transform = ::safeClass)
        .takeIf { it.isNotEmpty() && it.length <= 256 }?.let { put("causeClasses", it) }
}

private val safeFailureArtifacts = org.rtkcollector.core.session.SessionArtifactFile.entries.mapTo(mutableSetOf()) { it.fileName } +
    setOf("usb-connection", "session-directory")
private val safeFailureOperations = setOf("open", "open-usb", "create", "write", "append", "flush", "close", "sync")
private val safeFailureClassNames = setOf(
    "java.io.IOException", "java.io.FileNotFoundException", "java.io.EOFException",
    "java.io.InterruptedIOException", "java.nio.channels.ClosedChannelException",
    "java.nio.channels.ClosedByInterruptException", "java.nio.channels.AsynchronousCloseException",
    "java.lang.IllegalArgumentException", "java.lang.IllegalStateException", "java.lang.InterruptedException",
    "java.lang.NullPointerException", "java.lang.SecurityException", "java.lang.OutOfMemoryError",
    "java.net.SocketException", "java.net.SocketTimeoutException", "java.net.UnknownHostException",
    "javax.net.ssl.SSLException", "javax.net.ssl.SSLHandshakeException", "android.system.ErrnoException",
    "org.rtkcollector.core.capture.RawRecordingStorageException",
    "org.rtkcollector.core.session.SessionWriterOpenException",
    "org.rtkcollector.core.session.SessionWriterCleanupException",
)

internal fun isSafeExportFailureField(key: String, value: String): Boolean {
    if (value.isEmpty() || value.length > 256) return false
    fun knownClass(name: String) = name == "OtherFailure" || name in safeFailureClassNames
    return when (key) {
        "exceptionClass", "exception" -> knownClass(value)
        "operation" -> value in safeFailureOperations
        "artifact" -> value in safeFailureArtifacts
        "causeClasses" -> value.split(" -> ", limit = 5).let { it.size <= 4 && it.all(::knownClass) }
        "cleanupFailures" -> value.split("; ", limit = 5).let { issues ->
            issues.size <= 4 && issues.all { issue ->
                val parts = issue.split(':', limit = 4)
                parts.size == 3 && parts[0] in safeFailureArtifacts &&
                    parts[1] in safeFailureOperations && knownClass(parts[2])
            }
        }
        else -> false
    }
}

private fun safeFailureClass(error: Throwable): String =
    error.javaClass.name.takeIf(safeFailureClassNames::contains) ?: when (error) {
        is java.io.IOException -> "java.io.IOException"
        is SecurityException -> "java.lang.SecurityException"
        else -> "OtherFailure"
    }

internal fun failureCleanupIssues(error: Throwable): List<org.rtkcollector.core.session.SessionWriterIssue> = buildList {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = error
    while (current != null && seen.size < 4 && seen.add(current) && size < 4) {
        for (suppressed in current.suppressed.take(4)) {
            if (suppressed !is org.rtkcollector.core.session.SessionWriterCleanupException) continue
            val raw = suppressed.artifact == "receiver-rx.raw"
            add(org.rtkcollector.core.session.SessionWriterIssue.fromFailure(suppressed.artifact,
                if (raw) org.rtkcollector.core.session.SessionWriterIssueCategory.RAW_RX
                    else org.rtkcollector.core.session.SessionWriterIssueCategory.BINARY_SIDECAR,
                if (raw) org.rtkcollector.core.session.SessionWriterIssueSeverity.FATAL
                    else org.rtkcollector.core.session.SessionWriterIssueSeverity.DEGRADED,
                suppressed.operation, suppressed.cause ?: suppressed))
            if (size == 4) break
        }
        current = current.cause
    }
}

internal object ProcessDiagnosticIdentity {
    private val instance = UUID.randomUUID().toString()
    fun attributes(processId: Int): Map<String, String> =
        mapOf("processId" to processId.toString(), "processInstanceId" to instance)
}

internal val FAILURE_DIAGNOSTIC_KEYS = setOf("exceptionClass", "causeClasses", "artifact", "operation",
    "stage", "stageElapsedMillis", "startupGeneration", "processId", "processInstanceId", "cleanupFailures")
