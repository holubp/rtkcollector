package org.rtkcollector.core.session

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CorrectionSegmentsTest {
    @Test
    fun `cancelling an unpublished admission cannot rewrite any other decision or generation`() {
        val records = StringBuilder()
        val index = CorrectionSegmentIndex { records.append(it) }
        val begin = InputCursor(15, 0)
        val admitted = InputCursor(30, 25)
        index.begin(1, "source", begin)
        assertThrows(IllegalArgumentException::class.java) { index.cancelUnpublishedAdmission(1, admitted) }
        index.decide(1, SegmentDecision.Admit(listOf(FrameRange(0, 25)), 25), admitted)
        assertThrows(IllegalArgumentException::class.java) { index.cancelUnpublishedAdmission(2, admitted) }
        assertThrows(IllegalArgumentException::class.java) { index.cancelUnpublishedAdmission(1, begin) }
        val cancelled = InputCursor(35, 25)
        index.cancelUnpublishedAdmission(1, cancelled)
        assertThrows(IllegalArgumentException::class.java) { index.cancelUnpublishedAdmission(1, cancelled) }
        index.end(1, cancelled)
        val span = decode(records.toString()).single()
        assertEquals(SegmentDecision.Cancel, span.decision)
        assertEquals(cancelled, span.decisionAt)
        assertThrows(IllegalArgumentException::class.java) {
            decode(records.toString().replace("\"event\":\"cancel-unpublished\",\"generation\":1",
                "\"event\":\"cancel-unpublished\",\"generation\":2"))
        }
    }

    @Test
    fun `physical retries and restoration retain every generation and exact admission boundaries`() {
        val bytes = ByteArrayOutputStream()
        val index = CorrectionSegmentIndex { record -> bytes.write(record.toByteArray(Charsets.US_ASCII)) }
        val rover = Int.MAX_VALUE.toLong() + 100
        index.begin(1, "opaque-a", InputCursor(rover, 0))
        index.decide(1, SegmentDecision.Reject, InputCursor(rover + 30, 0))
        index.end(1, InputCursor(rover + 90, 0))
        index.begin(2, "opaque-a", InputCursor(rover + 100, 0))
        index.decide(2, SegmentDecision.Admit(emptyList(), 0), InputCursor(rover + 102, 0))
        index.end(2, InputCursor(rover + 300, 100))
        index.begin(3, "opaque-b", InputCursor(rover + 400, 100))
        index.decide(3, SegmentDecision.Cancel, InputCursor(rover + 430, 120))
        index.end(3, InputCursor(rover + 460, 120))
        index.begin(4, "opaque-a", InputCursor(rover + 500, 120))
        val ranges = listOf(FrameRange(123, 140), FrameRange(184, 201))
        index.decide(4, SegmentDecision.Admit(ranges, 201), InputCursor(rover + 750, 208))
        index.end(4, InputCursor(rover + 800, 230))
        val spans = readCorrectionSpans(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals(listOf(1L, 2L, 3L, 4L), spans.map { it.generation })
        assertEquals(listOf(2L, 4L), spans.filter { it.decision is SegmentDecision.Admit }.map { it.generation })
        assertEquals(listOf(0L, 100L, 120L, 230L), spans.map { it.end.correctionEnd })
        assertEquals(InputCursor(rover + 750, 208), spans.last().decisionAt)
        assertEquals(ranges, (spans.last().decision as SegmentDecision.Admit).probeRanges)
        assertEquals(201L, (spans.last().decision as SegmentDecision.Admit).resumeAt)
    }

    @Test
    fun `overlapping ranges failed durable decisions and incomplete indexes cannot imply admission`() {
        val lines = mutableListOf<String>()
        var fail = false
        val index = CorrectionSegmentIndex { record ->
            if (fail) throw IOException("test write failure")
            lines += record
        }
        index.begin(8, "one", InputCursor(15, 0))
        val overlap = SegmentDecision.Admit(listOf(FrameRange(2, 20), FrameRange(17, 26)), 26)
        assertThrows(IllegalArgumentException::class.java) { index.decide(8, overlap, InputCursor(22, 30)) }
        assertThrows(IllegalArgumentException::class.java) {
            index.decide(8, SegmentDecision.Admit(emptyList(), 8), InputCursor(22, 30))
        }
        fail = true
        assertThrows(IOException::class.java) {
            index.decide(8, SegmentDecision.Admit(emptyList(), 0), InputCursor(22, 30))
        }
        assertThrows(IllegalArgumentException::class.java) { index.end(8, InputCursor(23, 30)) }
        assertThrows(IllegalArgumentException::class.java) { decode(lines.joinToString("")) }
        fail = false
        index.decide(8, SegmentDecision.Reject, InputCursor(22, 30))
        index.end(8, InputCursor(23, 35))
        assertThrows(IllegalArgumentException::class.java) { index.begin(9, "another", InputCursor(24, 36)) }
        assertThrows(IllegalArgumentException::class.java) { decode(lines.joinToString("").dropLast(1)) }
        assertThrows(IllegalArgumentException::class.java) { decode((listOf(lines[1], lines[0]) + lines.last()).joinToString("")) }
        assertEquals(SegmentDecision.Reject, decode(lines.joinToString("")).single().decision)
    }

    private fun decode(text: String) = readCorrectionSpans(ByteArrayInputStream(text.toByteArray(Charsets.US_ASCII)))
}
