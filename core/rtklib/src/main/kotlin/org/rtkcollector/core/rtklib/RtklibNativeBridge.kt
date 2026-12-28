package org.rtkcollector.core.rtklib

class RtklibNativeBridge(
    private val loadLibrary: () -> Unit = { System.loadLibrary(LIBRARY_NAME) },
    private val nativeApi: NativeApi = JniNativeApi,
) : RtklibBackendFactory, RtklibPostprocessBackend {
    override fun create(): RtklibBackend {
        loadLibrary()
        return NativeBackend(nativeApi)
    }

    override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
        loadLibrary()
        val error = nativeApi.postprocess(
            preset = request.preset.name,
            roverFormat = request.roverFormat,
            frequencyCount = request.frequencyCount,
            solutionType = request.mode.name,
            receiverRxRaw = request.receiverRxRaw.toString(),
            correctionRtcm3 = request.correctionRtcm3.toString(),
            outputNmea = if (request.writeNmea) request.outputNmea.toString() else "",
            outputPos = if (request.writePos) request.outputPos.toString() else "",
            progress = request.progress,
            strictSegment = request.segmentGeneration != null,
        )
        return if (error.isNullOrBlank()) {
            RtklibPostprocessResult.success()
        } else if (request.segmentGeneration != null && error.startsWith(SEGMENT_GAP)) {
            RtklibPostprocessResult.failed(error.removePrefix(SEGMENT_GAP)).copy(insufficientData = true)
        } else {
            RtklibPostprocessResult.failed(error)
        }
    }

    interface NativeApi {
        fun version(): String
        fun create(): Long
        fun start(
            handle: Long,
            preset: String,
            roverFormat: String,
            correctionFormat: String,
            outputNmea: Boolean,
            outputPos: Boolean,
            frequencyCount: Int,
            serverCycleMillis: Int,
            serverBufferBytes: Int,
            solutionBufferBytes: Int,
        ): String?
        fun feed(handle: Long, streamKind: Int, bytes: ByteArray): Array<String>
        fun feed(handle: Long, streamKind: Int, bytes: ByteArray, mockGeneration: Long, mockGapBefore: Boolean): Array<String> =
            feed(handle, streamKind, bytes)
        fun snapshot(handle: Long): Array<String>
        fun postprocess(
            preset: String,
            roverFormat: String,
            frequencyCount: Int,
            solutionType: String,
            receiverRxRaw: String,
            correctionRtcm3: String,
            outputNmea: String,
            outputPos: String,
            progress: RtklibProgressListener?,
        ): String?
        fun postprocess(
            preset: String, roverFormat: String, frequencyCount: Int, solutionType: String,
            receiverRxRaw: String, correctionRtcm3: String, outputNmea: String, outputPos: String,
            progress: RtklibProgressListener?, strictSegment: Boolean,
        ): String? {
            require(!strictSegment) { "Native replay backend does not support strict correction segments." }
            return postprocess(preset, roverFormat, frequencyCount, solutionType,
                receiverRxRaw, correctionRtcm3, outputNmea, outputPos, progress)
        }
        fun stop(handle: Long)
        fun destroy(handle: Long)
    }

    private class NativeBackend(private val api: NativeApi) : RtklibBackend {
        private var handle: Long = 0L
        private var closed = false
        private var previousNativeNmeaText: String = ""
        private var previousNativePosText: String = ""

        override fun start(config: RtklibConfig): RtklibStartResult {
            if (closed) return RtklibStartResult.failed("RTKLIB native backend is closed")
            if (handle == 0L) {
                handle = api.create()
                if (handle == 0L) return RtklibStartResult.failed("RTKLIB native engine allocation failed")
            }
            val error = api.start(
                handle = handle,
                preset = config.preset.name,
                roverFormat = config.routePlan.roverInput.format?.name.orEmpty(),
                correctionFormat = config.routePlan.correctionInput.format?.name.orEmpty(),
                outputNmea = config.outputNmea,
                outputPos = config.outputPos,
                frequencyCount = config.frequencyCount,
                serverCycleMillis = config.serverCycleMillis,
                serverBufferBytes = config.serverBufferBytes,
                solutionBufferBytes = config.solutionBufferBytes,
            )
            return if (error.isNullOrBlank()) {
                previousNativeNmeaText = ""
                previousNativePosText = ""
                RtklibStartResult.started()
            } else {
                RtklibStartResult.failed(error)
            }
        }

        override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
            if (closed || handle == 0L) {
                return RtklibNativeOutputBatch(warning = "RTKLIB native backend is not open")
            }
            val values = api.feed(
                handle = handle,
                streamKind = chunk.streamKind.nativeOrdinal(),
                bytes = chunk.bytes,
                mockGeneration = chunk.mockGeneration ?: 0,
                mockGapBefore = chunk.mockGapBefore,
            )
            values[3] = newNativeText(values.getOrNull(3).orEmpty(), previousNativeNmeaText).also {
                previousNativeNmeaText = it.fullText
            }.delta
            values[4] = newNativeText(values.getOrNull(4).orEmpty(), previousNativePosText).also {
                previousNativePosText = it.fullText
            }.delta
            return values.toOutputBatch()
        }

        override fun snapshot(): RtklibEngineSnapshot {
            if (closed || handle == 0L) {
                return RtklibEngineSnapshot(
                    state = RtklibEngineState.STOPPED,
                    lastWarning = "RTKLIB native backend is not open",
                )
            }
            return api.snapshot(handle).toSnapshot()
        }

        override fun stop() {
            if (!closed && handle != 0L) {
                api.stop(handle)
            }
        }

        override fun close() {
            if (!closed) {
                runCatching { stop() }
                if (handle != 0L) {
                    api.destroy(handle)
                    handle = 0L
                }
                closed = true
            }
        }
    }

    private object JniNativeApi : NativeApi {
        override fun version(): String = nativeRtklibVersion()
        override fun create(): Long = nativeRtklibCreate()
        override fun start(
            handle: Long,
            preset: String,
            roverFormat: String,
            correctionFormat: String,
            outputNmea: Boolean,
            outputPos: Boolean,
            frequencyCount: Int,
            serverCycleMillis: Int,
            serverBufferBytes: Int,
            solutionBufferBytes: Int,
        ): String? = nativeRtklibStart(
            handle,
            preset,
            roverFormat,
            correctionFormat,
            outputNmea,
            outputPos,
            frequencyCount,
            serverCycleMillis,
            serverBufferBytes,
            solutionBufferBytes,
        )
        override fun feed(handle: Long, streamKind: Int, bytes: ByteArray): Array<String> =
            nativeRtklibFeed(handle, streamKind, bytes, 0, false)
        override fun feed(
            handle: Long, streamKind: Int, bytes: ByteArray, mockGeneration: Long, mockGapBefore: Boolean,
        ): Array<String> = nativeRtklibFeed(handle, streamKind, bytes, mockGeneration, mockGapBefore)
        override fun snapshot(handle: Long): Array<String> = nativeRtklibSnapshot(handle)
        override fun postprocess(
            preset: String,
            roverFormat: String,
            frequencyCount: Int,
            solutionType: String,
            receiverRxRaw: String,
            correctionRtcm3: String,
            outputNmea: String,
            outputPos: String,
            progress: RtklibProgressListener?,
        ): String? = postprocess(preset, roverFormat, frequencyCount, solutionType,
            receiverRxRaw, correctionRtcm3, outputNmea, outputPos, progress, strictSegment = false)
        override fun postprocess(
            preset: String, roverFormat: String, frequencyCount: Int, solutionType: String,
            receiverRxRaw: String, correctionRtcm3: String, outputNmea: String, outputPos: String,
            progress: RtklibProgressListener?, strictSegment: Boolean,
        ): String? = nativeRtklibPostprocess(
            preset,
            roverFormat,
            frequencyCount,
            solutionType,
            receiverRxRaw,
            correctionRtcm3,
            outputNmea,
            outputPos,
            outputNmea.isNotEmpty(),
            outputPos.isNotEmpty(),
            strictSegment,
            progress,
        )
        override fun stop(handle: Long) = nativeRtklibStop(handle)
        override fun destroy(handle: Long) = nativeRtklibDestroy(handle)
    }

    companion object {
        const val LIBRARY_NAME: String = "rtkcollector_rtklib"
        private const val SEGMENT_GAP = "RTKCOLLECTOR_SEGMENT_GAP:"
    }
}

private data class NativeTextDelta(val delta: String, val fullText: String)

private fun newNativeText(current: String, previous: String): NativeTextDelta =
    when {
        current.isEmpty() -> NativeTextDelta(delta = "", fullText = previous)
        previous.isNotEmpty() && current == previous -> NativeTextDelta(delta = "", fullText = previous)
        previous.isNotEmpty() && current.startsWith(previous) ->
            NativeTextDelta(delta = current.substring(previous.length), fullText = current)
        else -> NativeTextDelta(delta = current, fullText = current)
    }

private external fun nativeRtklibVersion(): String
private external fun nativeRtklibCreate(): Long
private external fun nativeRtklibStart(
    handle: Long,
    preset: String,
    roverFormat: String,
    correctionFormat: String,
    outputNmea: Boolean,
    outputPos: Boolean,
    frequencyCount: Int,
    serverCycleMillis: Int,
    serverBufferBytes: Int,
    solutionBufferBytes: Int,
): String?
private external fun nativeRtklibFeed(
    handle: Long, streamKind: Int, bytes: ByteArray, mockGeneration: Long, mockGapBefore: Boolean,
): Array<String>
private external fun nativeRtklibSnapshot(handle: Long): Array<String>
private external fun nativeRtklibPostprocess(
    preset: String,
    roverFormat: String,
    frequencyCount: Int,
    solutionType: String,
    receiverRxRaw: String,
    correctionRtcm3: String,
    outputNmea: String,
    outputPos: String,
    writeNmea: Boolean,
    writePos: Boolean,
    strictSegment: Boolean,
    progress: RtklibProgressListener?,
): String?
private external fun nativeRtklibStop(handle: Long)
private external fun nativeRtklibDestroy(handle: Long)

private fun RtklibInputStreamKind.nativeOrdinal(): Int =
    when (this) {
        RtklibInputStreamKind.ROVER -> 0
        RtklibInputStreamKind.CORRECTION -> 1
    }

private fun Array<String>.toOutputBatch(): RtklibNativeOutputBatch {
    val parsed = NativeResult.from(this)
    check(parsed.state != RtklibEngineState.FAILED) {
        parsed.error ?: "RTKLIB native processing failed"
    }
    return RtklibNativeOutputBatch(
        nmeaLines = parsed.nmeaLines,
        posLines = parsed.posLines,
        solution = parsed.solution,
        warning = parsed.warning,
    )
}

private fun Array<String>.toSnapshot(): RtklibEngineSnapshot {
    val parsed = NativeResult.from(this)
    return RtklibEngineSnapshot(
        state = parsed.state,
        latestSolution = parsed.solution,
        lastWarning = parsed.warning,
        lastError = parsed.error,
        decodedRoverEpochs = parsed.decodedRoverEpochs,
        decodedCorrectionMessages = parsed.decodedCorrectionMessages,
        serverRoverObservationMessages = parsed.decodedRoverEpochs,
        serverBaseObservationMessages = if (parsed.state == RtklibEngineState.RUNNING) parsed.baseObservationMessages else 0L,
    )
}

private data class NativeResult(
    val state: RtklibEngineState,
    val warning: String?,
    val error: String?,
    val nmeaLines: List<String>,
    val posLines: List<String>,
    val solution: RtklibSolutionSnapshot?,
    val decodedRoverEpochs: Long,
    val decodedCorrectionMessages: Long,
    val baseObservationMessages: Long = 0L,
) {
    companion object {
        fun from(values: Array<String>): NativeResult {
            fun value(index: Int): String = values.getOrNull(index).orEmpty()
            val fixClass = value(5).takeIf(String::isNotBlank)?.let {
                runCatching { RtklibFixClass.valueOf(it) }.getOrDefault(RtklibFixClass.INVALID)
            }
            val timestampMillis = value(6).toLongOrNull()
            val generation = value(16).toLongOrNull()?.takeIf { it > 0 }
            val roverEpoch = value(17).toLongOrNull()?.takeIf { it > 0 }
            val solutionUtc = value(18).toLongOrNull()?.takeIf { it > 0 }
            val solution = if (fixClass != null && timestampMillis != null) {
                RtklibSolutionSnapshot(
                    fixClass = fixClass,
                    timestampMillis = timestampMillis,
                    latDeg = value(7).toDoubleOrNull(),
                    lonDeg = value(8).toDoubleOrNull(),
                    ellipsoidalHeightM = value(9).toDoubleOrNull(),
                    horizontalAccuracyM = value(10).toDoubleOrNull(),
                    verticalAccuracyM = value(11).toDoubleOrNull(),
                    satellitesUsed = value(12).toIntOrNull(),
                    satelliteUsages = parseSatelliteUsages(value(15)),
                    mockProvenance = if (generation != null && roverEpoch != null && solutionUtc != null) {
                        RtklibMockProvenance(generation, roverEpoch, solutionUtc)
                    } else null,
                    gpstMillis = value(19).toLongOrNull()?.takeIf { it > 0 },
                    mslAltitudeM = value(20).toDoubleOrNull()?.takeIf(Double::isFinite),
                    northStdM = value(21).toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
                    eastStdM = value(22).toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
                )
            } else {
                null
            }
            return NativeResult(
                state = runCatching { RtklibEngineState.valueOf(value(0)) }.getOrDefault(RtklibEngineState.FAILED),
                warning = value(1).takeIf(String::isNotBlank),
                error = value(2).takeIf(String::isNotBlank),
                nmeaLines = value(3).lineSequence().filter(String::isNotBlank).toList(),
                posLines = value(4).lineSequence().filter(String::isNotBlank).toList(),
                solution = solution,
                decodedRoverEpochs = value(13).toLongOrNull() ?: 0L,
                decodedCorrectionMessages = value(14).toLongOrNull() ?: 0L,
                baseObservationMessages = value(23).toLongOrNull() ?: 0L,
            )
        }
    }
}

private fun parseSatelliteUsages(value: String): List<RtklibSatelliteUsage> =
    value.splitToSequence(';')
        .filter(String::isNotBlank)
        .mapNotNull { item ->
            val fields = item.split(',')
            val satelliteId = fields.getOrNull(0).orEmpty()
            val observationCode = fields.getOrNull(1).orEmpty()
            if (satelliteId.isBlank() || observationCode.isBlank()) {
                null
            } else {
                RtklibSatelliteUsage(
                    satelliteId = satelliteId,
                    observationCode = observationCode,
                    roverCn0DbHz = fields.getOrNull(2)?.toDoubleOrNull(),
                )
            }
        }
        .toList()
