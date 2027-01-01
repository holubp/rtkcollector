package org.rtkcollector.app.recording

import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TransferDiagnosticEvidenceTest {
    @Test fun directionalFailureAndRecoveryAreIndependentAndIgnoreRetiredAttempts() {
        val download = TransferDiagnosticEvidence(TransferDirection.DOWNLOAD) { 100L }
        val upload = TransferDiagnosticEvidence(TransferDirection.UPLOAD) { 100L }
        fun event(kind: TransferEvidenceKind, attempt: Long, reason: TransferReason = TransferReason.NONE) =
            TransferEvidence(1, attempt, 10 + attempt, kind, reason)
        val enable = event(TransferEvidenceKind.ENABLE, 1)
        assertNull(download.accept(enable))
        assertNull(upload.accept(enable))
        val auth = event(TransferEvidenceKind.REJECTION, 1, TransferReason.AUTHENTICATION)
        val firstDownload = assertNotNull(download.accept(auth))
        val firstUpload = assertNotNull(upload.accept(auth))
        assertEquals(DiagnosticCode.DOWNLOAD_START_FAILED, firstDownload.code)
        assertEquals(DiagnosticCode.UPLOAD_START_FAILED, firstUpload.code)
        assertEquals(DiagnosticCause.AUTHENTICATION, firstDownload.cause)
        assertNotEquals(firstDownload.owner, firstUpload.owner)
        assertNull(download.accept(auth))
        assertNull(download.accept(event(TransferEvidenceKind.RETRY, 2)))
        assertNull(download.accept(event(TransferEvidenceKind.PAYLOAD, 1)))
        val resumed = assertNotNull(download.accept(event(TransferEvidenceKind.PAYLOAD, 2)))
        assertEquals(DiagnosticCode.DOWNLOAD_RECOVERED, resumed.code)
        assertEquals(firstDownload.incident, resumed.incident)
        assertEquals(12L, resumed.elapsedMs)
        assertEquals(DiagnosticCode.DOWNLOAD_INTERRUPTED,
            download.accept(event(TransferEvidenceKind.DISCONNECT, 2, TransferReason.NETWORK_FAILURE))?.code)
        assertEquals(DiagnosticCode.UPLOAD_RECOVERED, upload.accept(event(TransferEvidenceKind.PAYLOAD, 1))?.code)
        assertNull(upload.accept(event(TransferEvidenceKind.RETIRE, 1)))
        assertNull(upload.accept(auth))
        assertNull(upload.accept(enable))
    }
}
