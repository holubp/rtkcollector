package org.rtkcollector.core.session

/** Streams allowed to open. Atomic metadata and session indexes are owned separately. */
class SessionFilePlan(files: Set<SessionArtifactFile>, private val deferAdvisory: Boolean = false) {
    private val files = files.toSet()

    operator fun contains(file: SessionArtifactFile): Boolean = file in files
    fun deferAdvisoryOpens(): SessionFilePlan = SessionFilePlan(files, deferAdvisory = true)
    fun isDeferred(file: SessionArtifactFile): Boolean =
        deferAdvisory && (file in independentlyOwnedSolutionFiles || file in independentlyOwnedBinaryFiles ||
            file == SessionArtifactFile.CORRECTION_SEGMENTS_JSONL ||
            file == SessionArtifactFile.TX_TO_RECEIVER_RAW ||
            file == SessionArtifactFile.CORRECTION_INPUT_RAW && SessionArtifactFile.CORRECTION_SEGMENTS_JSONL in files)

    companion object {
        fun raw(
            solutionFiles: Set<SessionArtifactFile> = independentlyOwnedSolutionFiles,
            indexedCorrections: Boolean = false,
        ): SessionFilePlan = SessionFilePlan(observationFiles + commonFiles + solutionFiles +
            listOfNotNull(SessionArtifactFile.CORRECTION_SEGMENTS_JSONL.takeIf { indexedCorrections }))

        fun solutionOnly(solutionFiles: Set<SessionArtifactFile>): SessionFilePlan =
            SessionFilePlan(commonFiles + solutionFiles)

        private val commonFiles = setOf(SessionArtifactFile.TX_TO_RECEIVER_RAW, SessionArtifactFile.EVENTS_JSONL)
        private val observationFiles = setOf(
            SessionArtifactFile.RECEIVER_RX_RAW,
            SessionArtifactFile.CORRECTION_INPUT_RAW,
            SessionArtifactFile.CORRECTION_INPUT_RTCM3,
            SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3,
            SessionArtifactFile.RTCM_EXTRACTED_RTCM3,
        )
    }
}
