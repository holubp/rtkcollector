package org.rtkcollector.app.recording

import java.io.ByteArrayOutputStream
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.correction.CorrectionStatus
import org.rtkcollector.core.correction.NtripConnectionState
import org.rtkcollector.core.correction.NtripRuntimeSnapshot
import org.rtkcollector.core.correction.NtripRuntimeState
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.StreamFingerprintAccumulator
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.readCorrectionSpans

class CorrectionHandoverDialTest {
    private val now = Instant.parse("2026-12-27T09:00:00Z").toEpochMilli()
    private val epoch = Math.floorMod(now - Instant.parse("1980-01-06T00:00:00Z").toEpochMilli() + 18_000L, 604_800_000L)
    private val streaming = CorrectionStatus(NtripConnectionState.STREAMING)

    @Test
    fun downloadProofIsNotUsbTx() {
        val raw = ByteArrayOutputStream()
        val proof = mutableListOf<Pair<Long, Long>>()
        val commitments = mutableListOf<Long>()
        val ingress = IndexedCorrectionIngress(RoverAdmission(), true, { raw.write(it) }, {})
        val packet = msm(epoch)
        val dial = CorrectionHandoverDial(
            "base-a", ingress, { 10L }, { now }, { null }, { true }, { true }, { false }, 15_000L,
            commit = { _, _ -> true }, retire = {},
            deliver = { generation, _ ->
                assertEquals(listOf(generation), commitments)
                assertEquals(listOf(generation to 10L), proof)
                false // Simulate a downstream delivery failure after authoritative receipt.
            },
            onState = { _, _ -> },
            onCommitted = { generation ->
                assertEquals(generation, ingress.acceptedGeneration())
                commitments += generation
            },
            onAcceptedPayload = { generation, at ->
                assertEquals(generation, ingress.acceptedGeneration())
                assertArrayEquals(packet, raw.toByteArray())
                proof += generation to at
            },
        )
        val generation = dial.beginDial()
        dial.onStatus(generation, streaming)
        assertEquals(listOf(generation), commitments)
        assertTrue(proof.isEmpty())
        dial.onPayload(generation, packet)
        dial.endDial(generation)
        dial.onPayload(generation, packet)
        assertEquals(listOf(generation to 10L), proof)
    }

    @Test
    fun stopAfterRawCorrectionAppendDoesNotExtendLiveReplay() {
        var running = true
        val raw = ByteArrayOutputStream()
        val delivered = ByteArrayOutputStream()
        val index = StringBuilder()
        val ingress = IndexedCorrectionIngress(RoverAdmission(), true, { bytes ->
            if (raw.size() > 0) running = false
            raw.write(bytes)
        }, { index.append(it) })
        val dial = CorrectionHandoverDial(
            "opaque-a", ingress, { 10L }, { now }, { null }, { true }, { running }, { false }, 15_000L,
            commit = { _, _ -> true }, retire = {}, deliver = { _, bytes -> delivered.write(bytes); true },
            onState = { _, _ -> },
        )
        val generation = dial.beginDial()
        dial.onStatus(generation, streaming)
        val first = msm(epoch)
        val withheld = msm(epoch + 100)
        dial.onPayload(generation, first)
        dial.onPayload(generation, withheld)
        dial.endDial(generation)
        assertArrayEquals(first, delivered.toByteArray())
        assertArrayEquals(first + withheld, raw.toByteArray())
        val span = readCorrectionSpans(index.toString().byteInputStream()).single()
        assertEquals((first.size + withheld.size).toLong(), span.end.correctionEnd)
        assertEquals(first.size.toLong(), span.liveExtent?.suffixEnd)
        val path = java.nio.file.Files.createTempFile("correction-stop-race-", ".raw")
        try {
            java.nio.file.Files.write(path, raw.toByteArray())
            val replay = ByteArrayOutputStream()
            SegmentedReplay.stageBase(path, span, replay)
            assertArrayEquals(first, replay.toByteArray())
        } finally { java.nio.file.Files.deleteIfExists(path) }
    }

    @Test
    fun casterRotationDuringFinalJournalWriteCancelsUnpublishedProof() {
        val index = StringBuilder()
        var currentOwner = 1L
        val ingress = IndexedCorrectionIngress(RoverAdmission(), true, {}, { record ->
            index.append(record)
            if (record.contains("\"outcome\":\"admit\"")) currentOwner++
        })
        val dial = CorrectionHandoverDial(
            "opaque-a", ingress, { 10L }, { now }, { null }, { currentOwner == 1L }, { true }, { true }, 15_000L,
            commit = { _, _ -> error("Rotated caster must not publish the source") }, retire = {},
            deliver = { _, _ -> error("Rotated caster must not route RTCM") }, onState = { _, _ -> },
            withDialAuthority = { release -> currentOwner == 1L && release() },
        )
        val generation = dial.beginDial()
        try {
            dial.onPayload(generation, msm(epoch))
            fail("Expected the pinned owner to reject the proof")
        } catch (_: IllegalStateException) {
            assertNull(ingress.acceptedGeneration())
        } finally {
            dial.endDial(generation)
        }
        assertEquals(SegmentDecision.Cancel, readCorrectionSpans(index.toString().byteInputStream()).single().decision)
    }

    @Test
    fun restorationAuthFailureCannotBecomeOrdinaryRetryAfterSocketCloses() {
        val restoration = LiveCorrectionAttempt { _, _ -> error("No proof on this socket.") }
        restoration.observe(NtripRuntimeSnapshot(NtripRuntimeState.AUTH_ERROR, true, false))
        restoration.observe(NtripRuntimeSnapshot(NtripRuntimeState.STOPPED, true, false))
        assertFalse(restoration.await(0))
        assertFalse(restoration.permitsOrdinaryRecovery())
        val timeout = LiveCorrectionAttempt { _, _ -> false }
        timeout.cancel()
        assertTrue(timeout.permitsOrdinaryRecovery())
    }

    @Test
    fun keepsProbeBytesInRawAndDeliversOnlyProofAndSuffixAfterCommit() {
        val raw = ByteArrayOutputStream()
        val delivered = ByteArrayOutputStream()
        val rover = RoverAdmission()
        val ingress = IndexedCorrectionIngress(rover, true, { raw.write(it) }, {})
        val retired = mutableListOf<Long>()
        val streamed = mutableListOf<Long>()
        var savedGeneration: Long? = null
        val dial = CorrectionHandoverDial(
            "base-b", ingress, { 10L }, { now }, { null }, { true }, { true }, { true }, 15_000L,
            commit = { generation, proof ->
                assertNotNull(proof)
                assertNull(ingress.acceptedGeneration())
                assertEquals(0, delivered.size())
                savedGeneration = generation
                true
            }, retire = retired::add, deliver = { generation, bytes ->
                assertEquals(savedGeneration, generation)
                delivered.write(bytes)
                true
            }, onState = { _, status -> if (status == streaming) assertNotNull(savedGeneration) },
            onAcceptedPayload = { generation, _ -> streamed += generation },
        )
        val generation = dial.beginDial()
        dial.onStatus(generation, streaming)
        val excluded = msm(epoch - 16_000)
        val proof = msm(epoch)
        val tail = msm(epoch + 100)
        dial.onPayload(generation, excluded + proof.copyOf(10))
        assertEquals(0, delivered.size())
        assertTrue(streamed.isEmpty())
        dial.onPayload(generation, proof.copyOfRange(10, proof.size) + tail.copyOf(8))
        dial.onPayload(generation, tail.copyOfRange(8, tail.size))
        dial.endDial(generation)
        dial.onPayload(generation, tail)
        assertEquals(listOf(generation), retired)
        assertArrayEquals(excluded + proof + tail, raw.toByteArray())
        assertArrayEquals(proof + tail, delivered.toByteArray())
        assertEquals(listOf(generation, generation), streamed)
    }

    @Test
    fun stopDuringDurableAdmissionPreventsCommitAndRouting() {
        var running = true
        var committed = false
        var routed = false
        var observedCommit = false
        val raw = ByteArrayOutputStream()
        val rover = RoverAdmission()
        val index = StringBuilder()
        val ingress = IndexedCorrectionIngress(rover, true, { raw.write(it) }, { row ->
            index.append(row)
            if (row.contains("\"generation\":2,") && row.contains("\"outcome\":\"admit\"")) running = false
        })
        fun acceptedA(bytes: ByteArray) {
            val a = ingress.begin("base-a")
            val start = ingress.correctionOffset()
            ingress.decide(a, SegmentDecision.Admit(emptyList(), start))
            ingress.payload(a, bytes)
            ingress.end(a)
        }
        val firstA = msm(epoch - 1000)
        acceptedA(firstA)
        val dial = CorrectionHandoverDial(
            "base-b", ingress, { 10L }, { now }, { null }, { true }, { running }, { true }, 15_000L,
            commit = { _, _ -> committed = true; true }, retire = {},
            deliver = { _, _ -> routed = true; true }, onState = { _, _ -> },
            onCommitted = { observedCommit = true },
        )
        val generation = dial.beginDial()
        val payload = msm(epoch)
        try {
            dial.onPayload(generation, payload)
            fail("Expected cancelled proof")
        } catch (_: IllegalStateException) {
            assertNull(ingress.acceptedGeneration())
        }
        dial.endDial(generation)
        assertFalse(committed)
        assertFalse(routed)
        assertFalse(observedCommit)
        assertNull(rover.admit(8, 1).correctionGeneration)
        running = true
        val restoredA = msm(epoch + 1000)
        acceptedA(restoredA)
        assertArrayEquals(firstA + payload + restoredA, raw.toByteArray())
        val integrity = checkNotNull(ingress.finish(StreamFingerprintAccumulator().finish()))
        assertEquals(raw.size().toLong(), integrity.correction.lengthBytes)
        val spans = readCorrectionSpans(index.toString().byteInputStream())
        assertEquals(listOf("base-a", "base-b", "base-a"), spans.map { it.sourceRef })
        assertTrue(spans[0].decision is SegmentDecision.Admit)
        assertEquals(SegmentDecision.Cancel, spans[1].decision)
        assertTrue(spans[2].decision is SegmentDecision.Admit)
        assertEquals(firstA.size.toLong(), spans[1].begin.correctionEnd)
        assertEquals((firstA.size + payload.size).toLong(), spans[2].begin.correctionEnd)
    }

    @Test
    fun restorationRejectsReplayedEpochAndAnotherStationWithoutBorrowingOtherCasterHistory() {
        val raw = ByteArrayOutputStream()
        val intake = IndexedCorrectionIngress(RoverAdmission(), true, { raw.write(it) }, {})
        val old = intake.begin("a")
        intake.decide(old, SegmentDecision.Admit(emptyList(), 0))
        intake.rememberObservation("a", old, now)
        intake.end(old)
        val delivered = mutableListOf<ByteArray>()
        fun candidate(sourceRef: String) = CorrectionHandoverDial(
            sourceRef, intake, { 10L }, { now }, { null }, { true }, { true }, { true }, 15_000L,
            commit = { _, _ -> true }, retire = {}, deliver = { _, bytes -> delivered.add(bytes) },
            onState = { _, _ -> }, expectedStationId = 7,
        )
        val wrongStation = msm(epoch, station = 8)
        val duplicate = msm(epoch)
        val next = msm(epoch + 100)
        val b = candidate("b")
        val bGeneration = b.beginDial()
        b.onPayload(bGeneration, wrongStation)
        assertNull(intake.acceptedGeneration())
        b.onPayload(bGeneration, duplicate)
        assertEquals(bGeneration, intake.acceptedGeneration())
        b.endDial(bGeneration)
        val a = candidate("a")
        val aGeneration = a.beginDial()
        a.onPayload(aGeneration, duplicate)
        assertNull(intake.acceptedGeneration())
        a.onPayload(aGeneration, next)
        assertEquals(aGeneration, intake.acceptedGeneration())
        a.endDial(aGeneration)
        assertEquals(2, delivered.size)
        assertArrayEquals(duplicate, delivered[0])
        assertArrayEquals(next, delivered[1])
        assertArrayEquals(wrongStation + duplicate + duplicate + next, raw.toByteArray())
    }

    private fun msm(epoch: Long, station: Long = 7L): ByteArray {
        val values = listOf(12 to 1074L, 12 to station, 30 to epoch, 19 to 0L, 64 to Long.MIN_VALUE,
            32 to (1L shl 30), 1 to 1L, 8 to 80L, 10 to 0L, 15 to 5L, 22 to 7L, 4 to 0L, 1 to 0L, 6 to 40L)
        val size = (values.sumOf { it.first } + 7) / 8
        val frame = ByteArray(size + 6)
        frame[0] = 0xd3.toByte()
        frame[2] = size.toByte()
        var bit = 24
        for ((width, value) in values) for (shift in width - 1 downTo 0) {
            val slot = bit / 8
            frame[slot] = (frame[slot].toInt() or (((value ushr shift) and 1L).toInt() shl (7 - bit % 8))).toByte()
            bit++
        }
        val crc = Rtcm3Extractor.crc24q(frame, frame.size - 3)
        repeat(3) { frame[frame.size - 3 + it] = (crc ushr ((2 - it) * 8)).toByte() }
        return frame
    }
}
