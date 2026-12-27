package org.rtkcollector.app.ui.ntrip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterDialSnapshot
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.StationCache
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.NtripSocket
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripSourcetableParser

class StationRefreshTest {
    @Test
    fun `cached rows arrive first and truncation does not erase the last good table`(@TempDir directory: Path) {
        val a = CasterRevision("A", 0)
        val b = CasterRevision("B", 0)
        val cache = StationCache(directory) { _, replace -> replace() }
        val old = NtripSourcetableParser.stations(row("old"))
        assertTrue(cache.replaceIfCurrent(a, old, 100))
        assertTrue(CachedStations(a, old, 100).freshAt(86_400_099))
        assertFalse(CachedStations(a, old, 100).freshAt(86_400_100))
        val finished = CountDownLatch(1)
        val events = mutableListOf<RefreshProgress>()
        val opened = mutableListOf<String>()
        val refresh = StationRefresh(cache, { owner(it) }, { true }, { 86_400_100L }, {
            object : NtripSocketConnector {
                override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                    opened += policy.endpoint.host
                    val body = if (policy.endpoint.host == "a.invalid") row("truncated")
                        else row("current") + "\r\nENDSOURCETABLE\r\n"
                    return socket(body)
                }
            }
        })
        refresh.start(listOf(a, b), false) { event ->
            events += event
            if (event == RefreshProgress.Finished) finished.countDown()
        }.use {
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        }
        assertEquals(listOf("a.invalid", "b.invalid"), opened)
        assertEquals(listOf("old"), (events.first() as RefreshProgress.Cached).tables.single().rows.map { it.mountpoint })
        assertEquals(listOf("old"), cache.read(a)?.rows?.map { it.mountpoint })
        assertEquals(listOf("current"), cache.read(b)?.rows?.map { it.mountpoint })
        assertEquals(1, events.filterIsInstance<RefreshProgress.Result>().count { it.problem != null })
    }

    @Test
    fun `owner rotation while queued rejects any dial and a late cache write`(@TempDir directory: Path) {
        val old = CasterRevision("A", 7, "old-secret-version")
        val next = CasterRevision("A", 7, "new-secret-version")
        val key = AtomicReference(old)
        val cache = StationCache(directory) { requested, action -> requested == key.get() && action() }
        val dialCount = AtomicInteger()
        val finished = CountDownLatch(1)
        val refresh = StationRefresh(cache, { owner(it) }, { it == key.get() }, connector = {
            object : NtripSocketConnector {
                override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                    dialCount.incrementAndGet()
                    return socket(row("wrong"))
                }
            }
        })
        refresh.start(listOf(old), true) { event ->
            if (event is RefreshProgress.Fetching) key.set(next)
            if (event == RefreshProgress.Finished) finished.countDown()
        }.use {
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        }
        assertEquals(0, dialCount.get())
        assertFalse(cache.replaceIfCurrent(old, NtripSourcetableParser.stations(row("wrong")), 100))
        assertNull(cache.read(next))
    }

    private fun owner(key: CasterRevision): CasterDialSnapshot =
        CasterDialSnapshot(key, key.casterId, NtripEndpointSecurityPolicy.systemTrust("${key.casterId.lowercase()}.invalid", 443),
            "NTRIP_V2_ONLY", credentials = null)

    private fun socket(body: String): NtripSocket = object : NtripSocket {
        override val input: InputStream = ByteArrayInputStream(("SOURCETABLE 200 OK\r\n\r\n" + body).toByteArray())
        override val output: OutputStream = ByteArrayOutputStream()
        override fun close() = Unit
    }

    private fun row(name: String): String = "STR;$name;Loc;RTCM 3.2;1077(1);2;GPS;NET;CZE;50;15;0;0;X;N;N;0;"
}
