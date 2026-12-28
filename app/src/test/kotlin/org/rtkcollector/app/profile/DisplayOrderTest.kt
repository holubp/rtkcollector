package org.rtkcollector.app.profile

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DisplayOrderTest {
    @Test
    fun `unreadable order state prevents backup publication from taking an empty snapshot`(@TempDir root: Path) {
        val location = root.resolve("order.json")
        val malformed = "{".toByteArray()
        Files.write(location, malformed)
        val graph = object : PreferenceCommitTarget {
            override fun allValues(): Map<String, *> = mapOf("settingsSets" to "old")
            override fun commit(changes: Map<String, StoredPreferenceValue?>): Boolean =
                error("Must not start publishing a graph with an unreadable prior order")
        }
        val journal = ProfileGraphJournal(GraphWithDisplayOrders(graph, DisplayOrderPersistence(location, { null })))
        assertThrows(org.json.JSONException::class.java) {
            journal.publish(mapOf("settingsSets" to "imported", DISPLAY_ORDERS_KEY to "{}")) {}
        }
        assertTrue(malformed.contentEquals(Files.readAllBytes(location)))
    }

    @Test
    fun `a second process death during order rollback retains the recovery marker`(@TempDir root: Path) {
        val location = root.resolve("order.json")
        val old = """{"COMMANDS":["old"]}"""
        val imported = """{"COMMANDS":["imported"]}"""
        val durable = mutableMapOf("settingsSets" to "old")
        class Death : Error()
        var dieBeforeFinalize = true
        var dieBeforeOrderRollback = false
        fun graph() = object : PreferenceCommitTarget {
            override fun allValues(): Map<String, *> = durable.toMap()
            override fun commit(changes: Map<String, StoredPreferenceValue?>): Boolean {
                if (dieBeforeFinalize && changes.keys == setOf(ProfileGraphJournal.JOURNAL_KEY) &&
                    changes[ProfileGraphJournal.JOURNAL_KEY] == null) throw Death()
                for ((key, value) in changes) {
                    if (value == null) durable.remove(key)
                    else durable[key] = (value as StoredPreferenceValue.StringValue).value
                }
                return true
            }
        }
        fun orders() = DisplayOrderPersistence(location, { old }) { from, to ->
            if (dieBeforeOrderRollback) throw Death()
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        fun journal() = ProfileGraphJournal(GraphWithDisplayOrders(graph(), orders()))
        assertThrows(Death::class.java) {
            journal().publish(mapOf("settingsSets" to "imported", DISPLAY_ORDERS_KEY to imported)) {}
        }
        assertEquals(imported, orders().allValues()[DISPLAY_ORDERS_KEY])
        assertTrue(ProfileGraphJournal.JOURNAL_KEY in durable)
        dieBeforeFinalize = false
        dieBeforeOrderRollback = true
        assertThrows(Death::class.java) { journal().requireRecovered() }
        assertTrue(ProfileGraphJournal.JOURNAL_KEY in durable)
        dieBeforeOrderRollback = false
        assertTrue(journal().requireRecovered())
        assertEquals("old", durable["settingsSets"])
        assertEquals(old, orders().allValues()[DISPLAY_ORDERS_KEY])
        assertFalse(ProfileGraphJournal.JOURNAL_KEY in durable)
    }

    @Test
    fun `failed atomic order publication leaves the restart view unchanged and never touches the graph`(@TempDir root: Path) {
        val location = root.resolve("order.json")
        val legacy = """{"COMMANDS":["second","first"]}"""
        val graphValues = mutableMapOf("activeSetupSelectionRevisions" to """{"running":5}""")
        var graphCommits = 0
        val graph = object : PreferenceCommitTarget {
            override fun allValues(): Map<String, *> = graphValues
            override fun commit(changes: Map<String, StoredPreferenceValue?>): Boolean {
                graphCommits++
                changes.forEach { (key, value) ->
                    if (value == null) graphValues.remove(key)
                    else graphValues[key] = (value as StoredPreferenceValue.StringValue).value
                }
                return true
            }
        }
        var diskFails = false
        val store = DisplayOrderPersistence(location, { legacy }) { from, to ->
            if (diskFails) throw IOException("test write failure")
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        val combined = GraphWithDisplayOrders(graph, store)
        fun change(order: String, revisions: String) = mapOf(
            DISPLAY_ORDERS_KEY to StoredPreferenceValue.StringValue(order),
            DISPLAY_ORDER_REVISIONS_KEY to StoredPreferenceValue.StringValue(revisions),
        )
        assertEquals(legacy, store.allValues()[DISPLAY_ORDERS_KEY])
        assertTrue(store.commit(change("""{"COMMANDS":["first","second"]}""", """{"COMMANDS":1}""")))
        val committed = store.allValues()
        diskFails = true
        assertFalse(store.commit(change(legacy, """{"COMMANDS":2}""")))
        assertEquals(committed, store.allValues())
        assertEquals(committed, DisplayOrderPersistence(location, { legacy }).allValues())
        assertEquals("""{"running":5}""", combined.value("activeSetupSelectionRevisions"))
        assertEquals(0, graphCommits)
        assertEquals(listOf("order.json"), Files.list(root).use { it.map { file -> file.fileName.toString() }.toList() })

        assertThrows(GraphPublicationException::class.java) {
            ProfileGraphJournal(combined).publish(mapOf(DISPLAY_ORDERS_KEY to legacy,
                "activeSetupSelectionRevisions" to """{"running":6}""")) {}
        }
        assertEquals(committed, DisplayOrderPersistence(location, { legacy }).allValues())
        assertEquals("""{"running":5}""", combined.value("activeSetupSelectionRevisions"))
        assertEquals(null, combined.value(ProfileGraphJournal.JOURNAL_KEY))
    }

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
        assertEquals(listOf("b2", "b1", "a"), draft.sortedIds(true, listOf("b2", "a", "b1")))
        assertEquals(listOf("a", "b2", "b1"), draft.sortedIds(false, listOf("b2", "a", "b1")))
        assertEquals(listOf("off", "b2", "a", "b1"), draft.merge(listOf("b2", "a", "b1")))
    }
}
