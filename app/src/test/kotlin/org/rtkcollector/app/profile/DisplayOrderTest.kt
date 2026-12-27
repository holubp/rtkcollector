package org.rtkcollector.app.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DisplayOrderTest {
    @Test
    fun `filtered edits replace visible slots in all eleven families`() {
        val full = listOf("M1", "U1", "M2", "U2")
        for (family in DisplayFamily.entries) {
            val draft = OrderDraft(family, full, listOf("M1", "M2"), full.associateWith { it }, "filter", 2)
            assertEquals(listOf("M2", "U1", "M1", "U2"), draft.merge(listOf("M2", "M1")))
            assertThrows(IllegalArgumentException::class.java) { draft.merge(listOf("U2", "M1")) }
            assertThrows(IllegalArgumentException::class.java) { draft.merge(listOf("M1", "M1")) }
            assertEquals(listOf("U2", "M2", "M3"), reconcileDisplayOrder(listOf("U2", "deleted"), listOf("M2", "U2", "M3")))
        }
    }

    @Test
    fun `reverse sorting keeps equal label order and leaves the Off position alone`() {
        val labels = linkedMapOf("off" to "Off", "b1" to "beta", "a" to "alpha", "b2" to "BETA")
        val draft = OrderDraft(DisplayFamily.NTRIP_CASTER_UPLOAD, labels.keys.toList(), listOf("b1", "a", "b2"), labels,
            "uploads", 0)
        assertEquals(listOf("a", "b1", "b2"), draft.sortedIds(false))
        assertEquals(listOf("b1", "b2", "a"), draft.sortedIds(true))
        assertEquals(listOf("off", "b2", "a", "b1"), draft.merge(listOf("b2", "a", "b1")))
    }
}
