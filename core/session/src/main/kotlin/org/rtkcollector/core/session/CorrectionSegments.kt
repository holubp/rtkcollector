package org.rtkcollector.core.session

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

data class InputCursor(val rxEnd: Long, val correctionEnd: Long) {
    init { require(rxEnd >= 0L && correctionEnd >= 0L) { "Negative input cursor." } }

    internal fun follows(previous: InputCursor): Boolean =
        rxEnd >= previous.rxEnd && correctionEnd >= previous.correctionEnd
}

data class FrameRange(val start: Long, val endExclusive: Long) {
    init { require(start >= 0L && endExclusive > start) { "Invalid half-open frame range." } }
}

sealed interface SegmentDecision {
    data class Admit(val probeRanges: List<FrameRange>, val resumeAt: Long) : SegmentDecision
    data object Reject : SegmentDecision
    data object Cancel : SegmentDecision
}

data class LiveCorrectionExtent(val probeFrames: Int, val suffixEnd: Long)

data class CorrectionSpan(
    val generation: Long,
    val sourceRef: String,
    val begin: InputCursor,
    val decision: SegmentDecision,
    val decisionAt: InputCursor,
    val end: InputCursor,
    val liveExtent: LiveCorrectionExtent? = null,
)

data class StreamFingerprint(val lengthBytes: Long, val sha256: String) {
    init {
        require(lengthBytes >= 0L && sha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid input fingerprint." }
    }
}

data class CorrectionInputIntegrity(
    val rover: StreamFingerprint,
    val correction: StreamFingerprint,
    val index: StreamFingerprint,
)

/** Repeated finish reads are safe; an owner may update only until its final fence. */
class StreamFingerprintAccumulator {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var length = 0L
    private var final: StreamFingerprint? = null

    fun appended(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset) {
        check(final == null) { "Input fingerprint is finalized." }
        val nextLength = Math.addExact(length, count.toLong())
        digest.update(bytes, offset, count)
        length = nextLength
    }

    fun finish(): StreamFingerprint = final ?: StreamFingerprint(length, digest.digest().toLowerHex()).also { final = it }
}

fun fingerprintCorrectionInput(input: InputStream): StreamFingerprint {
    val accumulator = StreamFingerprintAccumulator()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        accumulator.appended(buffer, count = count)
    }
    return accumulator.finish()
}

private fun ByteArray.toLowerHex(): String = buildString(size * 2) {
    val hex = "0123456789abcdef"
    for (byte in this@toLowerHex) {
        val value = byte.toInt() and 0xff
        append(hex[value shr 4])
        append(hex[value and 0xf])
    }
}

/** Callers must durably append each supplied record before advancing the routing owner. */
class CorrectionSegmentIndex(
    private val append: (String) -> Unit,
) {
    private var sequence = 0L
    private var indexBytes = 0L
    private var connections = 0
    private var lastGeneration = 0L
    private var lastEnd = InputCursor(0, 0)
    private var active: Attempt? = null

    private data class Attempt(
        val generation: Long, val sourceRef: String, val begin: InputCursor,
        val decision: SegmentDecision? = null, val decisionAt: InputCursor? = null,
    )

    @Synchronized
    fun begin(generation: Long, sourceRef: String, cursor: InputCursor) {
        require(active == null && generation > lastGeneration) { "Correction connection generation is not new." }
        require(connections < MAX_SPANS) { "Correction index exceeds its connection limit." }
        require(sourceRef.matches(OPAQUE_SOURCE)) { "Correction source reference must be opaque." }
        require(cursor.follows(lastEnd) && cursor.correctionEnd == lastEnd.correctionEnd) {
            "Correction bytes cannot occur between physical connections."
        }
        publish("begin", generation, cursor) { put("source", sourceRef) }
        connections++
        active = Attempt(generation, sourceRef, cursor)
    }

    @Synchronized
    fun decide(generation: Long, decision: SegmentDecision, cursor: InputCursor) {
        val current = requireNotNull(active?.takeIf { it.generation == generation && it.decision == null }) {
            "Correction connection does not own a pending decision."
        }
        require(cursor.follows(current.begin)) { "Decision precedes connection start." }
        val frozen = if (decision is SegmentDecision.Admit) decision.copy(probeRanges = decision.probeRanges.toList()) else decision
        if (frozen is SegmentDecision.Admit) validateAdmission(current.begin, cursor, frozen)
        publish("decision", generation, cursor) {
            when (frozen) {
                is SegmentDecision.Admit -> {
                    put("outcome", "admit")
                    put("resumeAt", frozen.resumeAt)
                    put("ranges", JSONArray(frozen.probeRanges.map { JSONArray(listOf(it.start, it.endExclusive)) }))
                }
                SegmentDecision.Reject -> put("outcome", "reject")
                SegmentDecision.Cancel -> put("outcome", "cancel")
            }
        }
        active = current.copy(decision = frozen, decisionAt = cursor)
    }

    /** The planned admission never reached the receiver or solver. */
    @Synchronized
    fun cancelUnpublishedAdmission(generation: Long, cursor: InputCursor) {
        val current = requireNotNull(active?.takeIf { it.generation == generation && it.decision is SegmentDecision.Admit }) {
            "Correction connection has no admission to cancel."
        }
        require(cursor.follows(checkNotNull(current.decisionAt))) { "Cancellation precedes admission." }
        publish("cancel-unpublished", generation, cursor)
        active = current.copy(decision = SegmentDecision.Cancel, decisionAt = cursor)
    }

    @Synchronized
    fun end(generation: Long, cursor: InputCursor, liveExtent: LiveCorrectionExtent? = null) {
        finish(generation, cursor, liveExtent)
    }

    internal fun finish(generation: Long, cursor: InputCursor, liveExtent: LiveCorrectionExtent? = null): CorrectionSpan {
        val current = requireNotNull(active?.takeIf { it.generation == generation && it.decision != null }) {
            "Correction connection must have its own decision before ending."
        }
        val decisionAt = requireNotNull(current.decisionAt)
        require(cursor.follows(decisionAt)) { "Correction connection ends before the decision." }
        if (liveExtent != null) {
            val admitted = requireNotNull(current.decision as? SegmentDecision.Admit) {
                "Only a published correction connection can have live bytes."
            }
            require(liveExtent.probeFrames in 0..admitted.probeRanges.size && liveExtent.suffixEnd in admitted.resumeAt..cursor.correctionEnd &&
                (liveExtent.probeFrames == admitted.probeRanges.size || liveExtent.suffixEnd == admitted.resumeAt)) {
                "Live extent is outside the admitted correction stream."
            }
        }
        publish("end", generation, cursor) {
            liveExtent?.let { put("liveProbeFrames", it.probeFrames).put("liveSuffixEnd", it.suffixEnd) }
        }
        active = null
        lastEnd = cursor
        lastGeneration = current.generation
        return CorrectionSpan(generation, current.sourceRef, current.begin, requireNotNull(current.decision), decisionAt, cursor, liveExtent)
    }

    @Synchronized
    fun isClosed(): Boolean = active == null

    private fun publish(event: String, generation: Long, cursor: InputCursor, fields: JSONObject.() -> Unit = {}) {
        val next = Math.addExact(sequence, 1)
        val record = JSONObject().put("version", 1).put("sequence", next).put("event", event)
            .put("generation", generation).put("rxEnd", cursor.rxEnd).put("correctionEnd", cursor.correctionEnd).apply(fields)
        val line = record.canonicalValue() + "\n"
        val nextBytes = indexBytes + line.length
        require(next <= MAX_RECORDS && nextBytes <= MAX_CORRECTION_INDEX_BYTES && line.length <= MAX_LINE_BYTES) {
            "Correction index exceeds its verification limits."
        }
        append(line)
        sequence = next
        indexBytes = nextBytes
    }
}

/** Reject torn records, implicit connections, duplicate fields and all ambiguous boundaries. */
fun readCorrectionSpans(input: InputStream): List<CorrectionSpan> {
    val reader = BufferedInputStream(input)
    val index = CorrectionSegmentIndex {}
    val completed = mutableListOf<CorrectionSpan>()
    var records = 0L
    var indexBytes = 0L
    while (true) {
        val line = reader.indexLine() ?: break
        indexBytes += line.length + 1
        require(++records <= MAX_RECORDS && indexBytes <= MAX_CORRECTION_INDEX_BYTES) {
            "Correction index exceeds its verification limits."
        }
        val record = try {
            JSONObject(line)
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid correction index record.")
        }
        require(record.canonicalValue() == line) { "Correction record is not canonical JSON." }
        require(record.exactLong("version") == 1L && record.exactLong("sequence") == records) {
            "Invalid correction index version or sequence."
        }
        val generation = record.exactLong("generation")
        val cursor = InputCursor(record.exactLong("rxEnd"), record.exactLong("correctionEnd"))
        when (record.optString("event")) {
            "begin" -> {
                record.requireFields("source")
                index.begin(generation, record.get("source") as? String ?: error("Invalid correction source."), cursor)
            }
            "decision" -> {
                val state = when (record.optString("outcome")) {
                    "admit" -> {
                        record.requireFields("outcome", "resumeAt", "ranges")
                        val ranges = record.getJSONArray("ranges")
                        require(ranges.length() <= MAX_RANGES) { "Too many admitted probe ranges." }
                        SegmentDecision.Admit(List(ranges.length()) { offset ->
                            val pair = ranges.getJSONArray(offset)
                            require(pair.length() == 2) { "Invalid correction range." }
                            FrameRange(exactInteger(pair.get(0)), exactInteger(pair.get(1)))
                        }, record.exactLong("resumeAt"))
                    }
                    "reject", "cancel" -> {
                        record.requireFields("outcome")
                        if (record.getString("outcome") == "reject") SegmentDecision.Reject else SegmentDecision.Cancel
                    }
                    else -> throw IllegalArgumentException("Unrecognized correction admission.")
                }
                index.decide(generation, state, cursor)
            }
            "cancel-unpublished" -> {
                record.requireFields()
                index.cancelUnpublishedAdmission(generation, cursor)
            }
            "end" -> {
                val extent = if (record.has("liveProbeFrames") || record.has("liveSuffixEnd")) {
                    record.requireFields("liveProbeFrames", "liveSuffixEnd")
                    LiveCorrectionExtent(Math.toIntExact(record.exactLong("liveProbeFrames")), record.exactLong("liveSuffixEnd"))
                } else {
                    record.requireFields()
                    null
                }
                completed += index.finish(generation, cursor, extent)
            }
            else -> throw IllegalArgumentException("Unrecognized correction index record.")
        }
    }
    require(index.isClosed()) { "Correction index contains an unfinished connection." }
    return completed.toList()
}

private const val MAX_RANGES = 8_192
private const val MAX_SPANS = 32_768
private const val MAX_RECORDS = MAX_SPANS * 4L
private const val MAX_LINE_BYTES = 786_432
const val MAX_CORRECTION_INDEX_BYTES = 16L * 1024 * 1024
private val OPAQUE_SOURCE = Regex("[A-Za-z0-9._-]{1,128}")
private val BASE_FIELDS = setOf("version", "sequence", "generation", "event", "rxEnd", "correctionEnd")

private fun JSONObject.requireFields(vararg extra: String) {
    require(keys().asSequence().toSet() == BASE_FIELDS + extra.toSet()) { "Unexpected correction index fields." }
}

private fun JSONObject.exactLong(field: String): Long = exactInteger(opt(field))

private fun exactInteger(value: Any?): Long = when (value) {
    is Long -> value
    is Int -> value.toLong()
    else -> throw IllegalArgumentException("Correction index offsets must be exact integers.")
}

private fun validateAdmission(begin: InputCursor, decisionAt: InputCursor, admission: SegmentDecision.Admit) {
    require(admission.resumeAt in begin.correctionEnd..decisionAt.correctionEnd) { "Correction suffix is outside this connection." }
    require(admission.probeRanges.size <= MAX_RANGES)
    require(admission.probeRanges.isNotEmpty() || admission.resumeAt == begin.correctionEnd) {
        "A direct admission must start at the connection's correction boundary."
    }
    var previous = begin.correctionEnd
    for (range in admission.probeRanges) {
        require(range.start >= previous && range.endExclusive <= admission.resumeAt) {
            "Admitted correction frame ranges overlap or are outside the probe."
        }
        previous = range.endExclusive
    }
}

private fun InputStream.indexLine(): String? {
    val line = ByteArrayOutputStream()
    while (true) {
        val next = read()
        if (next == -1 && line.size() == 0) return null
        require(next != -1) { "Torn correction index record." }
        if (next == '\n'.code) return String(line.toByteArray(), Charsets.US_ASCII)
        require(next in 0x20..0x7e && line.size() < MAX_LINE_BYTES) { "Invalid correction index framing." }
        line.write(next)
    }
}

private fun Any.canonicalValue(): String = when (this) {
    is JSONObject -> keys().asSequence().sorted().joinToString(",", "{", "}") { key ->
        "${JSONObject.quote(key)}:${get(key).canonicalValue()}"
    }
    is JSONArray -> (0 until length()).joinToString(",", "[", "]") { get(it).canonicalValue() }
    is String -> JSONObject.quote(this)
    is Int, is Long -> toString()
    else -> throw IllegalArgumentException("Unsupported correction index value.")
}
