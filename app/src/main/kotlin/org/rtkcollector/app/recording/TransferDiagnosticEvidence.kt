package org.rtkcollector.app.recording

import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.OperatorDiagnosticOwner

/** Serial delivery is independent of the caster connection and its alarm. */
internal class CorrectionTxDiagnosticEvidence {
    private val owner = OperatorDiagnosticOwner()
    private var generation = 0L
    private var incident = 0L
    private var previous: DiagnosticCause? = null

    @Synchronized
    fun accept(source: Long, failure: DiagnosticCause?): OperatorDiagnostic? {
        if (source < generation) return null
        if (source != generation) {
            generation = source
            previous = null
        }
        if (previous == failure) return null
        previous = failure
        return failure?.let {
            owner.event(++incident, DiagnosticCode.CORRECTION_RECEIVER_TX_FAILED, DiagnosticSeverity.WARNING, it)
        }
    }
}

/** Network delivery evidence, independently of alarm enablement, presentation and retry delay. */
internal class TransferDiagnosticEvidence(
    direction: TransferDirection,
    wallMillis: () -> Long = System::currentTimeMillis,
) {
    private val download = direction == TransferDirection.DOWNLOAD
    private val owner = OperatorDiagnosticOwner(wallMillis)
    private var source = 0L
    private var attempt = 0L
    private var active = false
    private var payloadSeen = false
    private var failed = false
    private var lastFailure: Pair<Long, DiagnosticCause>? = null
    private var incident = 0L

    @Synchronized
    fun accept(evidence: TransferEvidence): OperatorDiagnostic? {
        if (evidence.sourceGeneration < source) return null
        if (evidence.kind == TransferEvidenceKind.ENABLE) {
            if (evidence.sourceGeneration == source && attempt > 0) return null
            source = evidence.sourceGeneration
            attempt = evidence.attempt
            active = true
            payloadSeen = false
            failed = false
            lastFailure = null
            return null
        }
        if (!active || evidence.sourceGeneration != source || evidence.attempt < attempt) return null
        if (evidence.kind == TransferEvidenceKind.RETRY) {
            attempt = evidence.attempt
            return null
        }
        if (evidence.attempt != attempt) return null
        when (evidence.kind) {
            TransferEvidenceKind.RETIRE -> active = false
            TransferEvidenceKind.PAYLOAD -> {
                payloadSeen = true
                if (!failed) return null
                failed = false
                lastFailure = null
                val code = if (download) DiagnosticCode.DOWNLOAD_RECOVERED else DiagnosticCode.UPLOAD_RECOVERED
                return event(evidence, code, DiagnosticSeverity.INFO, DiagnosticCause.RECOVERED)
            }
            TransferEvidenceKind.DISCONNECT, TransferEvidenceKind.REJECTION -> {
                val cause = when (evidence.reason) {
                    TransferReason.AUTHENTICATION -> DiagnosticCause.AUTHENTICATION
                    TransferReason.AUTHORIZATION -> DiagnosticCause.AUTHORIZATION
                    TransferReason.TLS_VALIDATION, TransferReason.NETWORK_FAILURE -> DiagnosticCause.TRANSPORT
                    TransferReason.NONRETRYABLE_DENIAL -> DiagnosticCause.REJECTED
                    else -> DiagnosticCause.TIMEOUT
                }
                val key = attempt to cause
                if (lastFailure == key) return null
                lastFailure = key
                if (!failed) incident++
                failed = true
                val code = if (download) {
                    if (payloadSeen) DiagnosticCode.DOWNLOAD_INTERRUPTED else DiagnosticCode.DOWNLOAD_START_FAILED
                } else {
                    if (payloadSeen) DiagnosticCode.UPLOAD_INTERRUPTED else DiagnosticCode.UPLOAD_START_FAILED
                }
                return event(evidence, code, DiagnosticSeverity.WARNING, cause)
            }
            else -> Unit
        }
        return null
    }

    private fun event(evidence: TransferEvidence, code: DiagnosticCode, severity: DiagnosticSeverity,
        cause: DiagnosticCause): OperatorDiagnostic =
        owner.event(incident, code, severity, cause).copy(elapsedMs = evidence.elapsedMs)
}
