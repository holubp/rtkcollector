package org.rtkcollector.app.ui.ntrip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic
import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterDialSnapshot
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.StationCache
import org.rtkcollector.core.correction.NtripCredentials
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.NtripSocket
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripSourcetableParser
import org.rtkcollector.core.correction.NtripTransportMode
import org.rtkcollector.core.correction.SourcetableFailureKind

class StationRefreshTest {
    @Test
    fun `each failed caster attempt reports once without a rendering subscriber`(@TempDir directory: Path) {
        val authA = CasterRevision("private-auth-a", 1, "private-secret-ref-a")
        val authB = CasterRevision("private-auth-b", 1, "private-secret-ref-b")
        val tls = CasterRevision("private-tls", 1)
        val malformed = CasterRevision("private-malformed", 1)
        val stale = CasterRevision("private-stale", 1)
        val cacheFailure = CasterRevision("private-cache", 1)
        val healthy = CasterRevision("private-healthy", 1)
        val auth = NtripCredentials("private-caster-user", "private-caster-password")
        var failNextInstall = true
        val cache = StationCache(directory, install = { from, to ->
            if (failNextInstall) {
                failNextInstall = false
                throw IOException("/private-cache-path/stations.json")
            }
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
        }) { _, replace -> replace() }
        val diagnostics = mutableListOf<OperatorDiagnostic>()
        val completed = mutableListOf<RefreshProgress.Result>()
        val reportsAtResult = mutableListOf<Int>()
        val finished = CountDownLatch(1)
        val refresh = StationRefresh(
            cache, { key -> if (key == stale) null else owner(key, auth) }, { it != stale },
            connector = {
                object : NtripSocketConnector {
                    override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket = when (policy.endpoint.host) {
                        "${authA.casterId}.invalid", "${authB.casterId}.invalid" ->
                            socket("", "HTTP/1.1 401 private-wire-auth")
                        "${tls.casterId}.invalid" -> throw SSLHandshakeException("private-tls-peer")
                        "${malformed.casterId}.invalid" -> socket("STR;private-broken-mountpoint\r\nENDSOURCETABLE\r\n")
                        "${cacheFailure.casterId}.invalid" -> socket(row("private-dropped-mountpoint") + "\r\nENDSOURCETABLE\r\n")
                        "${healthy.casterId}.invalid" -> socket(row("private-good-mountpoint") + "\r\nENDSOURCETABLE\r\n")
                        else -> error("Unexpected caster dial")
                    }
                }
            },
            report = { diagnostics += it; false },
        )

        refresh.start(listOf(authA, authB, tls, malformed, stale, cacheFailure, healthy), true) { progress ->
            if (progress is RefreshProgress.Result) {
                completed += progress
                reportsAtResult += diagnostics.size
            }
            if (progress == RefreshProgress.Finished) finished.countDown()
        }.use { assertTrue(finished.await(5, TimeUnit.SECONDS)) }

        assertEquals(
            listOf(
                SourcetableFailureKind.AUTHENTICATION, SourcetableFailureKind.AUTHENTICATION, SourcetableFailureKind.TLS,
                SourcetableFailureKind.MALFORMED, SourcetableFailureKind.STALE_OWNER, SourcetableFailureKind.OTHER, null,
            ),
            completed.map { it.failureKind },
        )
        assertNull(cache.read(cacheFailure))
        assertEquals(listOf("private-good-mountpoint"), cache.read(healthy)?.rows?.map { it.mountpoint })
        val expected = listOf(
            DiagnosticCause.AUTHENTICATION, DiagnosticCause.AUTHENTICATION, DiagnosticCause.TLS_HANDSHAKE,
            DiagnosticCause.INVALID, DiagnosticCause.STALE, DiagnosticCause.FAILED,
        )
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 6), reportsAtResult)
        assertEquals(expected.groupingBy { it }.eachCount(), diagnostics.groupingBy { it.cause }.eachCount())
        assertEquals(expected.size, diagnostics.map { it.owner to it.incident }.toSet().size)
        diagnostics.forEach { event ->
            assertSafeUiDiagnostic(
                event, DiagnosticCode.SWITCH_REFRESH_CASTER_FAILED, DiagnosticSeverity.ERROR, event.cause,
                "private-", auth.username, auth.password,
            )
        }
    }

    @Test
    fun `connection and credential errors retain distinct safe causes`() {
        assertEquals(DiagnosticCause.DNS, SourcetableFailureKind.DNS.diagnosticCause())
        assertEquals(DiagnosticCause.CONNECTION_REFUSED, SourcetableFailureKind.REFUSED.diagnosticCause())
        assertEquals(DiagnosticCause.TLS_HANDSHAKE, SourcetableFailureKind.TLS.diagnosticCause())
        assertEquals(DiagnosticCause.AUTHENTICATION, SourcetableFailureKind.AUTHENTICATION.diagnosticCause())
        assertEquals(DiagnosticCause.AUTHORIZATION, SourcetableFailureKind.AUTHORIZATION.diagnosticCause())
        assertEquals(DiagnosticCause.CANCELLED, SourcetableFailureKind.CANCELLED.diagnosticCause())
    }

    @Test
    fun `failure is typed and retains cache while complete empty replaces it`(@TempDir directory: Path) {
        val key = CasterRevision("A", 0)
        val cache = StationCache(directory) { _, replace -> replace() }
        assertTrue(cache.replaceIfCurrent(key, NtripSourcetableParser.stations(row("old")), 100))
        var wire = "STR;broken\r\nENDSOURCETABLE\r\n"
        val refresh = StationRefresh(cache, { owner(it) }, { true }, connector = {
            object : NtripSocketConnector {
                override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket = socket(wire)
            }
        })
        val failed = runRefresh(refresh, key)
        assertEquals(SourcetableFailureKind.MALFORMED, failed.failureKind)
        assertEquals(listOf("old"), cache.read(key)?.rows?.map { it.mountpoint })
        wire = "ENDSOURCETABLE\r\n"
        val empty = runRefresh(refresh, key)
        assertNull(empty.failureKind)
        assertTrue(checkNotNull(cache.read(key)).rows.isEmpty())
        assertTrue(checkNotNull(empty.table).rows.isEmpty())
    }
    @Test
    fun `cancelled same revision install never publishes even when cleanup fails`(@TempDir directory: Path) {
        val key = CasterRevision("A", 0)
        var allowed = true
        var cancelOnInstall = false
        val cache = StationCache(directory, install = { from, to ->
            java.nio.file.Files.move(from, to)
            if (cancelOnInstall) allowed = false
        }, discard = { throw java.io.IOException("held snapshot") }) { _, action -> action() }
        assertTrue(cache.replaceIfCurrent(key, NtripSourcetableParser.stations(row("old")), 100))
        cancelOnInstall = true
        assertFalse(cache.replaceIfCurrent(key, NtripSourcetableParser.stations(row("cancelled")), 200) { allowed })
        assertEquals(2L, java.nio.file.Files.list(directory).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") }.count()
        })
        assertEquals(listOf("old"), cache.read(key)?.rows?.map { it.mountpoint })
    }

    @Test
    fun `cache sync does not hold owner authorization and a rotated revision is not published`(@TempDir directory: Path) {
        val old = CasterRevision("A", 0)
        val new = CasterRevision("A", 1)
        var current = old
        val ownerLock = Any()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = StationCache(directory, sync = { stream ->
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "test did not release cache sync" }
            stream.fd.sync()
        }) { requested, action -> synchronized(ownerLock) { requested == current && action() } }
        val publication = FutureTask {
            store.replaceIfCurrent(old, NtripSourcetableParser.stations(row("old")), 100)
        }
        val rotate = FutureTask { synchronized(ownerLock) { current = new } }
        Thread(publication, "fake-cache-sync").apply { isDaemon = true; start() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            Thread(rotate, "fake-caster-update").apply { isDaemon = true; start() }
            rotate.get(2, TimeUnit.SECONDS)
        } finally {
            release.countDown()
        }
        assertFalse(publication.get(5, TimeUnit.SECONDS))
        assertNull(store.read(new))
        assertEquals(0L, java.nio.file.Files.list(directory).use { it.count() })
    }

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

    @Test
    fun rotatedOwnerNeverDialsStaleEndpointOrPublishesItsLateTable(@TempDir directory: Path) {
        val loopback = InetAddress.getByName("127.0.0.1")
        val old = CasterRevision("A", 7, "old-secret-version")
        val next = CasterRevision("A", 8, "new-secret-version")
        val current = AtomicReference(old)
        val cache = StationCache(directory) { requested, action -> requested == current.get() && action() }
        ServerSocket(0, 1, loopback).use { a ->
            ServerSocket(0, 1, loopback).use { b ->
                val oldCredentials = NtripCredentials("test-old", "sentinel-old")
                val newCredentials = NtripCredentials("test-new", "sentinel-new")
                val oldSnapshot = loopbackOwner(old, a.localPort, oldCredentials)
                val newSnapshot = loopbackOwner(next, b.localPort, newCredentials)
                val refresh = StationRefresh(cache, { key -> when (key) {
                    old -> oldSnapshot
                    next -> newSnapshot
                    else -> null
                } }, { it == current.get() })
                // The old request already owns its connection. Rotate only after its headers
                // arrive, before treating the returned table as an authorized publication.
                val aReply = reply(a, oldCredentials, "retired") { current.set(next) }
                val bReply = reply(b, newCredentials, "current") {}
                val aResult = runRefresh(refresh, old)
                assertTrue(aReply.get(6, TimeUnit.SECONDS))
                assertNull(aResult.table)
                assertNull(cache.read(old))
                val bResult = runRefresh(refresh, next)
                assertTrue(bReply.get(6, TimeUnit.SECONDS))
                assertEquals(listOf("current"), bResult.table?.rows?.map { it.mountpoint })
                assertEquals(listOf("current"), cache.read(next)?.rows?.map { it.mountpoint })

                // A stale queued snapshot must stop before any socket opens, even if a resolver
                // delivered it. Returning a fake socket makes an unwanted dial observable.
                val dials = AtomicInteger()
                val stale = StationRefresh(cache, { oldSnapshot }, { it == current.get() }, connector = {
                    object : NtripSocketConnector {
                        override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                            dials.incrementAndGet()
                            return socket(row("wrong") + "\r\nENDSOURCETABLE\r\n")
                        }
                    }
                })
                assertNull(runRefresh(stale, old).table)
                assertEquals(0, dials.get())
                val diagnostics = listOf(aResult, bResult, oldSnapshot, newSnapshot, cache.read(next)).joinToString()
                assertFalse(diagnostics.contains(oldCredentials.password))
                assertFalse(diagnostics.contains(newCredentials.password))
            }
        }
    }

    private fun loopbackOwner(key: CasterRevision, port: Int, auth: NtripCredentials): CasterDialSnapshot =
        CasterDialSnapshot(key, "Test caster", NtripEndpointSecurityPolicy.systemTrust("127.0.0.1", port)
            .copy(transport = NtripTransportMode.PLAINTEXT), "NTRIP_V2_ONLY", auth)

    private fun runRefresh(refresh: StationRefresh, revision: CasterRevision): RefreshProgress.Result {
        val finished = CountDownLatch(1)
        val result = AtomicReference<RefreshProgress.Result>()
        refresh.start(listOf(revision), true) {
            if (it is RefreshProgress.Result) result.set(it)
            if (it == RefreshProgress.Finished) finished.countDown()
        }.use { assertTrue(finished.await(7, TimeUnit.SECONDS)) }
        return checkNotNull(result.get()) { "No station result" }
    }

    private fun reply(server: ServerSocket, auth: NtripCredentials, name: String, onRequest: () -> Unit): FutureTask<Boolean> {
        val task = FutureTask {
            server.soTimeout = 8_000
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                val headers = generateSequence(reader::readLine).takeWhile(String::isNotEmpty).take(16).toList()
                val token = Base64.getEncoder().encodeToString("${auth.username}:${auth.password}".toByteArray(Charsets.US_ASCII))
                val valid = headers.firstOrNull() == "GET / HTTP/1.1" &&
                    headers.filter { it.startsWith("Authorization:") } == listOf("Authorization: Basic $token")
                onRequest()
                socket.getOutputStream().apply {
                    write(("SOURCETABLE 200 OK\r\n\r\n" + row(name) + "\r\nENDSOURCETABLE\r\n")
                        .toByteArray(Charsets.US_ASCII))
                    flush()
                }
                valid
            }
        }
        Thread(task, "fake-caster-$name").apply { isDaemon = true; start() }
        return task
    }

    private fun owner(key: CasterRevision, credentials: NtripCredentials? = null): CasterDialSnapshot =
        CasterDialSnapshot(key, key.casterId, NtripEndpointSecurityPolicy.systemTrust("${key.casterId.lowercase()}.invalid", 443),
            "NTRIP_V2_ONLY", credentials)

    private fun socket(body: String, status: String = "SOURCETABLE 200 OK"): NtripSocket = object : NtripSocket {
        override val input: InputStream = ByteArrayInputStream(("$status\r\n\r\n" + body).toByteArray())
        override val output: OutputStream = ByteArrayOutputStream()
        override fun close() = Unit
    }

    private fun row(name: String): String = "STR;$name;Loc;RTCM 3.2;1077(1);2;GPS;NET;CZE;50;15;0;0;X;N;N;0;"
}
