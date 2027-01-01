package org.rtkcollector.app.recording

import org.rtkcollector.core.capture.RxAdmission
import java.util.concurrent.Executor

internal enum class RateProof { VERIFIED, ABSENT, INCONCLUSIVE }

/** Interface-only RED checkpoint. No worker, decoder, or proof publication yet. */
internal class ReceiverVerificationTap(family: String, worker: Executor) : AutoCloseable {
    fun arm(generation: Long, attempt: Long, firstOffset: Long) = Unit

    fun offer(attempt: Long, admission: RxAdmission, receivedMs: Long, bytes: ByteArray) = Unit

    fun proofFor(attempt: Long): RateProof = RateProof.INCONCLUSIVE

    override fun close() = Unit
}
