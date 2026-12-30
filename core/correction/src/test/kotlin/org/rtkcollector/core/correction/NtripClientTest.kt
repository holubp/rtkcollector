package org.rtkcollector.core.correction

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NtripClientTest {
    @Test fun `incidental debug strings never expose source or rover credentials`() {
        val password = "test-secret-value"
        val credentials = NtripCredentials("user", password)
        val source = NtripSourceUploadRequest("mount", password, DEFAULT_NTRIP_USER_AGENT)
        assertFalse(credentials.toString().contains(password))
        assertFalse(source.toString().contains(password))
        assertTrue(source.render().startsWith("SOURCE $password /mount"))
    }

    @Test
    fun `sourcetable TLS failure does not expose handshake material`() {
        val markers = listOf(
            "sourcetable-password-marker", "Basic c291cmNldGFibGU=",
            "GET / HTTP/1.1", "certificate-bytes-marker", "private-key-marker",
        )
        val connector = object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket =
                throw javax.net.ssl.SSLHandshakeException(markers.joinToString(" "))
        }
        val client = NtripSourcetableClient(
            NtripSourcetableRequest(
                NtripEndpointSecurityPolicy.systemTrust("localhost", 2101),
                NtripCredentials("user", markers[0]),
            ),
            connector,
        )
        val exposed = assertThrows(Exception::class.java) { client.fetch() }.toString()
        markers.forEach { assertFalse(exposed.contains(it)) }
    }

    @Test
    fun `hostile caster status never enters correction failure or state`() {
        val secret = "correction-password-marker"
        val basicToken = java.util.Base64.getEncoder()
            .encodeToString("user:$secret".toByteArray(Charsets.UTF_8))
        val markers = listOf(
            secret, basicToken,
            "GET /PRIVATE HTTP/1.1", "certificate-bytes-marker", "private-key-marker",
        )
        val response = "HTTP/1.1 403 " + markers.joinToString(" ") + "\r\n\r\n"
        val socket = FakeNtripSocket(response.toByteArray())
        val connector = FakeNtripSocketConnector(socket)
        val statuses = mutableListOf<CorrectionStatus>()
        val request = NtripRequest("caster.example", 2101, "PRIVATE",
            NtripCredentials("user", secret))
        val failure = (NtripClient(request, connector).connectOnce(onState = statuses::add)
            as NtripConnectionResult.Failure).failure
        val exposed = failure.message + failure.cause + statuses.mapNotNull(CorrectionStatus::lastError).joinToString()
        markers.forEach { assertFalse(exposed.contains(it)) }
    }

    @Test
    fun `default stream request user agent is accepted by strict ntrip casters`() {
        val request = NtripRequest(
            host = "caster.example",
            port = 2101,
            mountpoint = "MOUNT",
        )

        val rendered = request.render()

        assertTrue(rendered.contains("User-Agent: NTRIP RtkCollector/1.0-RC4\r\n"))
        assertTrue(rendered.contains("Ntrip-Version: Ntrip/2.0\r\n"))
    }

    @Test
    fun `default sourcetable request user agent is accepted by strict ntrip casters`() {
        val request = NtripSourcetableRequest(
            host = "caster.example",
            port = 2101,
        )

        val rendered = request.render()

        assertTrue(rendered.contains("User-Agent: NTRIP RtkCollector/1.0-RC4\r\n"))
        assertTrue(rendered.contains("Ntrip-Version: Ntrip/2.0\r\n"))
    }

    @Test
    fun `request rendering uses ntrip v2 headers by default`() {
        val request = NtripRequest(
            host = "caster.example",
            port = 2101,
            mountpoint = "MOUNT",
            credentials = NtripCredentials(username = "rover", password = "secret"),
            userAgent = "RtkCollectorTest/1",
        )

        val rendered = request.render()

        assertTrue(rendered.startsWith("GET /MOUNT HTTP/1.1\r\n"))
        assertTrue(rendered.contains("Host: caster.example:2101\r\n"))
        assertTrue(rendered.contains("User-Agent: RtkCollectorTest/1\r\n"))
        assertTrue(rendered.contains("Ntrip-Version: Ntrip/2.0\r\n"))
        assertTrue(rendered.contains("Connection: close\r\n"))
        assertTrue(rendered.contains("Authorization: Basic cm92ZXI6c2VjcmV0\r\n"))
        assertTrue(rendered.endsWith("\r\n\r\n"))
    }

    @Test
    fun `request rendering can use ntrip v1 compatibility headers`() {
        val request = NtripRequest(
            host = "caster.example",
            port = 2101,
            mountpoint = "MOUNT",
            credentials = NtripCredentials(username = "rover", password = "secret"),
            userAgent = "RtkCollectorTest/1",
            protocolVersion = NtripProtocolVersion.NTRIP_V1,
        )

        val rendered = request.render()

        assertTrue(rendered.startsWith("GET /MOUNT HTTP/1.0\r\n"))
        assertTrue(rendered.contains("Host: caster.example:2101\r\n"))
        assertTrue(rendered.contains("User-Agent: RtkCollectorTest/1\r\n"))
        assertTrue(rendered.contains("Ntrip-Version: Ntrip/1.0\r\n"))
        assertTrue(rendered.contains("Connection: close\r\n"))
        assertTrue(rendered.contains("Authorization: Basic cm92ZXI6c2VjcmV0\r\n"))
        assertTrue(rendered.endsWith("\r\n\r\n"))
    }

    @Test
    fun `rover correction download remains a get client request`() {
        val request = NtripRequest(
            host = "caster.example",
            port = 2101,
            mountpoint = "MOUNT",
            credentials = NtripCredentials(username = "rover", password = "secret"),
            userAgent = "RtkCollectorTest/1",
            protocolVersion = NtripProtocolVersion.NTRIP_V1,
        )

        val rendered = request.render()

        assertTrue(rendered.startsWith("GET /MOUNT HTTP/1.0\r\n"))
        assertTrue(rendered.contains("Authorization: Basic cm92ZXI6c2VjcmV0\r\n"))
        assertFalse(rendered.startsWith("SOURCE "))
        assertFalse(rendered.contains("Source-Agent:"))
    }

    @Test
    fun `username only sends basic empty password for both plaintext download requests`() {
        val credentials = NtripCredentials("rover", "")
        val policy = NtripEndpointSecurityPolicy.systemTrust("caster.invalid", 2101)
            .copy(transport = NtripTransportMode.PLAINTEXT)
        NtripProtocolVersion.entries.forEach { version ->
            val correction = NtripRequest(policy, "BASE", credentials, protocolVersion = version).render()
            val discovery = NtripSourcetableRequest(policy, credentials, protocolVersion = version).render()
            assertTrue(correction.contains("Authorization: Basic cm92ZXI6\r\n"))
            assertTrue(discovery.contains("Authorization: Basic cm92ZXI6\r\n"))
        }
    }

    @Test
    fun `sourcetable request renders caster root without mountpoint`() {
        val request = NtripSourcetableRequest(
            host = "caster.example",
            port = 2101,
            credentials = NtripCredentials(username = "rover", password = "secret"),
            userAgent = "RtkCollectorTest/1",
        )

        val rendered = request.render()

        assertTrue(rendered.startsWith("GET / HTTP/1.1\r\n"))
        assertTrue(rendered.contains("Host: caster.example:2101\r\n"))
        assertTrue(rendered.contains("User-Agent: RtkCollectorTest/1\r\n"))
        assertTrue(rendered.contains("Ntrip-Version: Ntrip/2.0\r\n"))
        assertTrue(rendered.contains("Authorization: Basic cm92ZXI6c2VjcmV0\r\n"))
        assertTrue(rendered.endsWith("\r\n\r\n"))
    }

    @Test
    fun `sourcetable parser extracts unique str mountpoints in order`() {
        val raw = """
            SOURCETABLE 200 OK
            CAS;caster.example;2101;Example caster
            STR;MOUNT_A;Example A;RTCM 3.2;1004(1),1005(10);2;GPS;EUREF;CZE;50.0;14.0;0;1;none;B;N;0;
            STR;MOUNT_B;Example B;RTCM 3.3;1077(1);2;GPS+GAL;EUREF;CZE;49.0;15.0;0;1;none;B;N;0;
            STR;MOUNT_A;Duplicate;RTCM 3.2;;;;;;;;
            ENDSOURCETABLE
        """.trimIndent().replace("\n", "\r\n")

        val mountpoints = NtripSourcetableParser.mountpoints(raw)

        assertEquals(listOf("MOUNT_A", "MOUNT_B"), mountpoints)
    }

    @Test
    fun `sourcetable returns validated rows and reports safe typed failures`() {
        val request = NtripSourcetableRequest(host = "caster.example", port = 2101)
        fun response(body: String) = NtripSourcetableClient(request,
            FakeNtripSocketConnector(FakeNtripSocket(body.toByteArray())))
        val row = "STR;BASE;Loc;RTCM 3.2;1077(1);2;GPS;NET;CZE;50;15;0;0;X;N;N;0;\r\n"
        val prefix = "SOURCETABLE 200 OK\r\n\r\n"
        val good = response(prefix + row + "ENDSOURCETABLE\r\n").fetch()
        assertEquals(listOf("BASE"), good.stations.map { it.mountpoint })
        assertFalse(good.toString().contains("BASE"))
        assertTrue(response(prefix + "ENDSOURCETABLE\r\n").fetch().stations.isEmpty())
        val cases = listOf(
            "HTTP/1.1 401 secret\r\n\r\n" to SourcetableFailureKind.AUTHENTICATION,
            "HTTP/1.1 403 secret\r\n\r\n" to SourcetableFailureKind.AUTHORIZATION,
            prefix + row to SourcetableFailureKind.INCOMPLETE,
            prefix + "ENDSOURCETABLE" to SourcetableFailureKind.INCOMPLETE,
            prefix + row + "STR;broken\r\nENDSOURCETABLE\r\n" to SourcetableFailureKind.MALFORMED,
            "HTTP/1.1 200 OK\r\nContent-Length: 42\r\nTransfer-Encoding: chunked\r\n\r\n" to SourcetableFailureKind.MALFORMED,
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n" to SourcetableFailureKind.INCOMPLETE,
        )
        cases.forEach { (wire, expected) ->
            val failure = assertThrows(SourcetableException::class.java) { response(wire).fetch() }
            assertEquals(expected, failure.kind)
            assertTrue(!failure.toString().contains("secret"))
        }
        listOf(
            java.net.UnknownHostException("secret") to SourcetableFailureKind.DNS,
            java.net.SocketTimeoutException("secret") to SourcetableFailureKind.TIMEOUT,
            java.net.ConnectException("secret") to SourcetableFailureKind.REFUSED,
            javax.net.ssl.SSLException("secret") to SourcetableFailureKind.TLS,
            IOException("secret") to SourcetableFailureKind.OTHER,
        ).forEach { (exception, expected) ->
            val connector = object : NtripSocketConnector {
                override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket = throw exception
            }
            val failure = assertThrows(SourcetableException::class.java) { NtripSourcetableClient(request, connector).fetch() }
            assertEquals(expected, failure.kind)
            assertEquals(null, failure.cause)
            assertTrue(!failure.toString().contains("secret"))
        }
        val cancelled = response(prefix + "ENDSOURCETABLE\r\n").apply { cancel() }
        assertEquals(SourcetableFailureKind.CANCELLED,
            assertThrows(SourcetableException::class.java) { cancelled.fetch() }.kind)
    }

    @Test
    fun `sourcetable client fetches and parses mountpoints`() {
        val socket = FakeNtripSocket(
            inputBytes = (
                "SOURCETABLE 200 OK\r\n" +
                    "\r\n" +
                    "STR;MOUNT_A;Example A;RTCM 3.2;;2;GPS;NET;CZE;50;14;0;0;\r\n" +
                    "STR;MOUNT_B;Example B;RTCM 3.3;;2;GPS;NET;CZE;50;14;0;0;\r\n" +
                    "ENDSOURCETABLE\r\n"
                ).toByteArray(),
        )
        val client = NtripSourcetableClient(
            request = NtripSourcetableRequest(
                host = "caster.example",
                port = 2101,
                userAgent = "RtkCollectorTest/1",
            ),
            connector = FakeNtripSocketConnector(socket),
        )

        val result = client.fetch()

        assertEquals(listOf("MOUNT_A", "MOUNT_B"), result.mountpoints)
        assertTrue(socket.outputText().startsWith("GET / HTTP/1.1\r\n"))
    }

    @Test
    fun `sourcetable read rejects unsuccessful or incomplete tables`() {
        val row = "STR;BASE;Base in Prague;RTCM 3.2;1077(1);2;GPS;NET;CZE;50;14;0;0;X;N;N;0;\r\n"
        val response = "SOURCETABLE 200 OK\r\n\r\n"
        val marker = "ENDSOURCETABLE\r\n"
        listOf(
            "HTTP/1.1 401 Unauthorized\r\n\r\n$row$marker",
            "SOURCETABLE 403 Forbidden\r\n\r\n$row$marker",
            "$response$row",
            "$response${row.replace("Base in Prague", "ENDSOURCETABLE")}",
            "$response${row.repeat(1_048_576 / row.length + 1)}$marker",
            "HTTP/1.1 200 OK\r\nContent-Length: ${row.length + marker.length + 20}\r\n\r\n$row$marker",
        ).forEachIndexed { index, bytes ->
            val socket = FakeNtripSocket(bytes.toByteArray(Charsets.US_ASCII))
            val client = NtripSourcetableClient(NtripSourcetableRequest(host = "caster.example", port = 2101),
                FakeNtripSocketConnector(socket))
            assertThrows(IOException::class.java, { client.fetch() }, "invalid response $index")
        }
    }

    @Test
    fun `sourcetable reads a successful chunked table even when rows cross chunks`() {
        val body = "STR;BASE;Example;RTCM 3.2;;2;GPS;NET;CZE;50;14;0;0;\r\nENDSOURCETABLE\r\n"
        val chunks = body.chunked(5).joinToString("") { "${it.length.toString(16)}\r\n$it\r\n" }
        val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$chunks"
        fun fetch(ending: String): NtripSourcetableResult {
            val socket = FakeNtripSocket((response + ending).toByteArray(Charsets.US_ASCII))
            return NtripSourcetableClient(NtripSourcetableRequest(host = "caster.example", port = 2101),
                FakeNtripSocketConnector(socket)).fetch()
        }
        assertEquals(listOf("BASE"), fetch("0\r\n\r\n").mountpoints)
        assertThrows(IOException::class.java) { fetch("") }
    }


    @Test
    fun `tls selected socket receives exact correction request bytes`() {
        val socket = FakeNtripSocket("ICY 200 OK\r\n\r\n".toByteArray())
        val connector = TlsInjectedNtripSocketConnector(socket)
        val request = NtripRequest(
            policy = NtripEndpointSecurityPolicy.systemTrust("caster.example", 2101),
            mountpoint = "MOUNT",
            credentials = NtripCredentials("rover", "secret"),
            userAgent = "NTRIP RtkCollector/test",
        )

        NtripClient(request, connector).connectOnce()

        assertEquals(NtripTransportMode.TLS, connector.connectedPolicy?.transport)
        assertEquals(
            "GET /MOUNT HTTP/1.1\r\n" +
                "Host: caster.example:2101\r\n" +
                "User-Agent: NTRIP RtkCollector/test\r\n" +
                "Ntrip-Version: Ntrip/2.0\r\n" +
                "Connection: close\r\n" +
                "Authorization: Basic cm92ZXI6c2VjcmV0\r\n\r\n",
            socket.outputText(),
        )
    }

    @Test
    fun `tls selected socket receives exact sourcetable request bytes`() {
        val socket = FakeNtripSocket("SOURCETABLE 200 OK\r\n\r\nENDSOURCETABLE\r\n".toByteArray())
        val connector = TlsInjectedNtripSocketConnector(socket)
        val request = NtripSourcetableRequest(
            policy = NtripEndpointSecurityPolicy.systemTrust("caster.example", 2101),
            credentials = NtripCredentials("rover", "secret"),
            userAgent = "NTRIP RtkCollector/test",
        )

        NtripSourcetableClient(request, connector).fetch()

        assertEquals(NtripTransportMode.TLS, connector.connectedPolicy?.transport)
        assertEquals(
            "GET / HTTP/1.1\r\n" +
                "Host: caster.example:2101\r\n" +
                "User-Agent: NTRIP RtkCollector/test\r\n" +
                "Ntrip-Version: Ntrip/2.0\r\n" +
                "Connection: close\r\n" +
                "Authorization: Basic cm92ZXI6c2VjcmV0\r\n\r\n",
            socket.outputText(),
        )
    }

    @Test
    fun `request rejects crlf in rendered host mountpoint and user agent fields`() {
        assertThrows(IllegalArgumentException::class.java) {
            NtripEndpoint.parse("caster.example\r\nX-Bad: yes", 2101)
        }
        assertThrows(IllegalArgumentException::class.java) {
            defaultRequest().copy(mountpoint = "MOUNT\r\nX-Bad: yes")
        }
        assertThrows(IllegalArgumentException::class.java) {
            defaultRequest().copy(userAgent = "RtkCollector\r\nX-Bad: yes")
        }
    }

    @Test
    fun `http 403 response is rejected as authorization failure`() {
        val connector = FakeNtripSocketConnector(
            FakeNtripSocket(inputBytes = "HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray()),
        )
        val client = NtripClient(request = defaultRequest(), connector = connector)

        val result = client.connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        assertEquals(NtripFailureKind.AUTHORIZATION_FAILED, (result as NtripConnectionResult.Failure).failure.kind)
    }

    @Test
    fun `authentication failures do not enter reconnect loop`() {
        val connector = QueueingNtripSocketConnector(
            FakeNtripSocket(inputBytes = "HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray()),
            FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray()),
        )
        val states = mutableListOf<NtripConnectionState>()
        val client = NtripClient(
            request = defaultRequest(),
            connector = connector,
            reconnectPolicy = NtripReconnectPolicy(maxAttempts = 2, delayMillis = 0),
        )

        val result = client.runWithReconnect(onState = { states += it.state })

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        assertEquals(NtripFailureKind.AUTHORIZATION_FAILED, (result as NtripConnectionResult.Failure).failure.kind)
        assertFalse(states.contains(NtripConnectionState.RECONNECT_WAIT))
    }

    @Test
    fun `v2 request can fall back to v1 compatibility on unsupported caster response`() {
        val v2Socket = FakeNtripSocket(inputBytes = "HTTP/1.1 505 HTTP Version Not Supported\r\n\r\n".toByteArray())
        val v1Socket = FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray() + byteArrayOf(0x01, 0x02))
        val connector = QueueingNtripSocketConnector(
            v2Socket,
            v1Socket,
        )
        val streamed = ByteArrayOutputStream()
        val client = NtripClient(
            request = defaultRequest(),
            connector = connector,
            reconnectPolicy = NtripReconnectPolicy(maxAttempts = 1, delayMillis = 0),
        )

        val result = client.runWithReconnect(onRtcmBytes = { streamed.write(it) })

        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertArrayEquals(byteArrayOf(0x01, 0x02), streamed.toByteArray())
        assertTrue(v2Socket.outputText().startsWith("GET /MOUNT HTTP/1.1\r\n"))
        assertTrue(v1Socket.outputText().startsWith("GET /MOUNT HTTP/1.0\r\n"))
    }

    @Test
    fun `physical generations encompass failed opens fallback and recovery without socket overlap`() {
        val operations = mutableListOf<String>()
        var generation = 0L
        var opened = false
        var attempts = 0
        val lifecycle = object : CorrectionDialLifecycle {
            override fun beginDial(): Long = (++generation).also { operations += "begin:$it" }
            override fun onPayload(generation: Long, bytes: ByteArray) {
                assertTrue(opened)
                operations += "data:$generation:${bytes.single()}"
            }
            override fun endDial(generation: Long) {
                assertFalse(opened)
                operations += "end:$generation"
            }
        }
        val client = NtripClient(defaultRequest(), object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                assertFalse(opened)
                operations += "dial:$generation"
                val response = when (++attempts) {
                    1 -> throw java.io.IOException("Test connection refused")
                    2 -> "HTTP/1.1 505 HTTP Version Not Supported\r\n\r\n".toByteArray()
                    else -> "ICY 200 OK\r\n\r\n".toByteArray() + byteArrayOf(0x33)
                }
                opened = true
                return object : NtripSocket by FakeNtripSocket(response) {
                    override fun close() {
                        assertTrue(opened)
                        operations += "close:$generation"
                        opened = false
                    }
                }
            }
        }, NtripReconnectPolicy(maxAttempts = 3, delayMillis = 0), dialLifecycle = lifecycle)

        val reconnects = mutableListOf<Long?>()
        val result = client.runWithReconnect(onState = {
            if (it.state == NtripConnectionState.RECONNECT_WAIT) reconnects += it.failureAttempt
        })
        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertEquals(listOf(1L, 3L), reconnects)
        assertEquals(listOf("begin:1", "dial:1", "end:1",
            "begin:2", "dial:2", "close:2", "end:2",
            "begin:3", "dial:3", "data:3:51", "close:3", "end:3",
            "begin:4", "dial:4", "data:4:51", "close:4", "end:4"), operations)
    }

    @Test
    fun `typed rejection arrives before dial retirement without trusting observer delivery`() {
        val progress = mutableListOf<String>()
        val socket = FakeNtripSocket("HTTP/1.1 401 Unauthorized\r\n\r\n".toByteArray())
        val client = NtripClient(defaultRequest(), FakeNtripSocketConnector(socket), dialLifecycle =
            object : CorrectionDialLifecycle {
                override fun beginDial(): Long = 7L
                override fun onPayload(generation: Long, bytes: ByteArray) = error("Rejected stream sent payload")
                override fun onOutcome(generation: Long, failure: NtripFailureKind?) {
                    progress += "outcome:$generation:$failure"
                    error("Advisory observer failed")
                }
                override fun endDial(generation: Long) { progress += "retired:$generation" }
            },
        )
        val result = client.connectOnce() as NtripConnectionResult.Failure
        assertEquals(NtripFailureKind.AUTHENTICATION_FAILED, result.failure.kind)
        assertEquals(7L, result.failure.physicalAttempt)
        assertEquals(listOf("outcome:7:AUTHENTICATION_FAILED", "retired:7"), progress)
    }

    @Test
    fun `failed socket close prevents compatibility replacement and does not report retirement`() {
        var begins = 0
        var dials = 0
        var ends = 0
        val client = NtripClient(defaultRequest(), object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                dials++
                return object : NtripSocket by FakeNtripSocket(
                    "HTTP/1.1 505 HTTP Version Not Supported\r\n\r\n".toByteArray(),
                ) {
                    override fun close() { throw java.io.IOException("Test close unconfirmed") }
                }
            }
        }, NtripReconnectPolicy(maxAttempts = 3, delayMillis = 0), dialLifecycle = object : CorrectionDialLifecycle {
            override fun beginDial(): Long = (++begins).toLong()
            override fun onPayload(generation: Long, bytes: ByteArray) = Unit
            override fun endDial(generation: Long) { ends++ }
        })
        val result = client.runWithReconnect() as NtripConnectionResult.Failure
        assertEquals(NtripFailureKind.DIAL_OWNERSHIP_FAILED, result.failure.kind)
        assertNull(result.failure.physicalAttempt)
        assertEquals(1, begins)
        assertEquals(1, dials)
        assertEquals(0, ends)
    }

    @Test
    fun `caster binding invalidated in connect closes without transmitting the request or retrying`() {
        val socket = FakeNtripSocket("ICY 200 OK\r\n\r\n".toByteArray())
        var current = true
        var closes = 0
        var opens = 0
        val client = NtripClient(defaultRequest(), object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                opens++
                current = false
                return object : NtripSocket by socket {
                    override fun close() { closes++ }
                }
            }
        }, NtripReconnectPolicy(maxAttempts = 3, delayMillis = 0), authorizeDial = { current })
        val result = client.runWithReconnect() as NtripConnectionResult.Failure
        assertEquals(NtripFailureKind.DIAL_OWNERSHIP_FAILED, result.failure.kind)
        assertEquals(1, opens)
        assertEquals(1, closes)
        assertTrue(socket.outputText().isEmpty())
    }

    @Test
    fun `binding invalidated during durable dial preparation retires without opening a socket`() {
        var current = true
        var opens = 0
        val retired = mutableListOf<Long>()
        val client = NtripClient(defaultRequest(), object : NtripSocketConnector {
            override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
                opens++
                error("A superseded caster must not be contacted.")
            }
        }, NtripReconnectPolicy(maxAttempts = 3, delayMillis = 0), authorizeDial = { current },
            dialLifecycle = object : CorrectionDialLifecycle {
                override fun beginDial(): Long { current = false; return 73L }
                override fun onPayload(generation: Long, bytes: ByteArray) = Unit
                override fun endDial(generation: Long) { retired += generation }
            })
        val result = client.runWithReconnect() as NtripConnectionResult.Failure
        assertEquals(NtripFailureKind.DIAL_OWNERSHIP_FAILED, result.failure.kind)
        assertEquals(0, opens)
        assertEquals(listOf(73L), retired)
    }

    @Test
    fun `redacted metadata does not expose plaintext credentials`() {
        val request = NtripRequest(
            host = "caster.example",
            port = 2101,
            mountpoint = "MOUNT",
            credentials = NtripCredentials(username = "rover", password = "secret-token"),
        )

        val metadata = request.toRedactedMetadata().toString()

        assertTrue(metadata.contains("caster.example"))
        assertTrue(metadata.contains("MOUNT"))
        assertTrue(metadata.contains("rover"))
        assertFalse(metadata.contains("secret-token"))
    }

    @Test
    fun `sourcetable response is rejected as typed failure`() {
        val connector = FakeNtripSocketConnector(
            FakeNtripSocket(
                inputBytes = "SOURCETABLE 200 OK\r\n\r\nSTR;MOUNT;RTCM 3\r\nENDSOURCETABLE\r\n".toByteArray(),
            ),
        )
        val client = NtripClient(request = defaultRequest(), connector = connector)

        val result = client.connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        assertEquals(NtripFailureKind.SOURCETABLE_RESPONSE, (result as NtripConnectionResult.Failure).failure.kind)
    }

    @Test
    fun `http 401 response is rejected as authentication failure`() {
        val connector = FakeNtripSocketConnector(
            FakeNtripSocket(inputBytes = "HTTP/1.1 401 Unauthorized\r\n\r\n".toByteArray()),
        )
        val client = NtripClient(request = defaultRequest(), connector = connector)

        val result = client.connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        assertEquals(NtripFailureKind.AUTHENTICATION_FAILED, (result as NtripConnectionResult.Failure).failure.kind)
    }

    @Test
    fun `accepted response streams rtcm payload bytes to callback`() {
        val connector = FakeNtripSocketConnector(
            FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray() + byteArrayOf(0xD3.toByte(), 0x00, 0x13)),
        )
        val streamed = ByteArrayOutputStream()
        val client = NtripClient(request = defaultRequest(), connector = connector)

        val result = client.connectOnce { chunk -> streamed.write(chunk) }

        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertArrayEquals(byteArrayOf(0xD3.toByte(), 0x00, 0x13), streamed.toByteArray())
    }

    @Test
    fun `http chunked stream is decoded before rtcm callback`() {
        val connector = FakeNtripSocketConnector(
            FakeNtripSocket(
                inputBytes = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Transfer-Encoding: chunked\r\n" +
                        "\r\n" +
                        "3\r\nabc\r\n" +
                        "4\r\ndefg\r\n" +
                        "0\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            ),
        )
        val streamed = ByteArrayOutputStream()
        val client = NtripClient(request = defaultRequest(), connector = connector)

        val result = client.connectOnce { chunk -> streamed.write(chunk) }

        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertEquals(7, (result as NtripConnectionResult.Completed).bytesRead)
        assertArrayEquals("abcdefg".toByteArray(Charsets.US_ASCII), streamed.toByteArray())
    }

    @Test
    fun `response header exceeding 64 kib is rejected without exposing header bytes`() {
        val marker = "untrusted-header-marker"
        val response = "ICY 200 OK\r\nX-Test: $marker" + "a".repeat(65_536) + "\r\n\r\n"
        val result = NtripClient(defaultRequest(), FakeNtripSocketConnector(FakeNtripSocket(response.toByteArray())))
            .connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        val failure = (result as NtripConnectionResult.Failure).failure
        assertEquals(NtripFailureKind.STREAM_FAILED, failure.kind)
        assertFalse(failure.message.contains(marker))
        assertFalse(failure.toString().contains(marker))
    }

    @Test
    fun `chunk size metadata line exceeding 8 kib is rejected without exposing line`() {
        val marker = "untrusted-chunk-marker"
        val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
            marker + "a".repeat(8_192) + "\r\n"
        val input = PrefixThenEofInputStream(response.toByteArray())
        val result = NtripClient(defaultRequest(), FakeNtripSocketConnector(FakeNtripSocket(input)))
            .connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        val failure = (result as NtripConnectionResult.Failure).failure
        assertEquals(NtripFailureKind.STREAM_FAILED, failure.kind)
        assertFalse(failure.toString().contains(marker))
        assertTrue(input.bytesConsumed < response.length)
    }

    @Test
    fun `chunk trailers have a bounded aggregate size`() {
        val trailers = (1..9).joinToString(separator = "") { "X-$it: ${"a".repeat(8_000)}\r\n" }
        val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n" + trailers + "\r\n"
        val result = NtripClient(defaultRequest(), FakeNtripSocketConnector(FakeNtripSocket(response.toByteArray())))
            .connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        assertEquals(NtripFailureKind.STREAM_FAILED, (result as NtripConnectionResult.Failure).failure.kind)
    }

    @Test
    fun `chunk sizes reject negative malformed and overflowing values without echoing input`() {
        listOf("-1", "not-hex-secret", "8000000000000000").forEach { sizeLine ->
            val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$sizeLine\r\n"
            val result = NtripClient(
                defaultRequest(),
                FakeNtripSocketConnector(FakeNtripSocket(response.toByteArray())),
            ).connectOnce()

            assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
            val failure = (result as NtripConnectionResult.Failure).failure
            assertEquals(NtripFailureKind.STREAM_FAILED, failure.kind)
            assertFalse(failure.toString().contains(sizeLine))
        }
    }

    @Test
    fun `large declared chunk reads payload incrementally with bounded read requests`() {
        val header = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n100000\r\n"
            .toByteArray(Charsets.US_ASCII)
        val input = PrefixThenEofInputStream(header + byteArrayOf(0xD3.toByte(), 0x01))
        val result = NtripClient(defaultRequest(), FakeNtripSocketConnector(FakeNtripSocket(input)))
            .connectOnce()

        assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
        assertTrue(input.maxRequestedRead <= 4_096, "read request was ${input.maxRequestedRead} bytes")
    }

    @Test
    fun `valid one mebibyte chunk streams without a whole chunk size ceiling`() {
        val payload = ByteArray(1_048_576) { (it % 251).toByte() }
        val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n100000\r\n"
            .toByteArray(Charsets.US_ASCII) + payload + "\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val input = PrefixThenEofInputStream(response)
        val streamed = ByteArrayOutputStream()
        val result = NtripClient(defaultRequest(), FakeNtripSocketConnector(FakeNtripSocket(input)))
            .connectOnce(onRtcmBytes = { streamed.write(it) })

        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertEquals(payload.size.toLong(), (result as NtripConnectionResult.Completed).bytesRead)
        assertArrayEquals(payload, streamed.toByteArray())
        assertTrue(input.maxRequestedRead <= 4_096, "read request was ${input.maxRequestedRead} bytes")
    }

    @Test
    fun `truncated chunk payload and missing payload terminator fail cleanly`() {
        listOf("3\r\nab\r\n", "1\r\naXX").forEach { chunkTail ->
            val response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$chunkTail"
            val result = NtripClient(
                defaultRequest(),
                FakeNtripSocketConnector(FakeNtripSocket(response.toByteArray())),
            ).connectOnce()
            assertInstanceOf(NtripConnectionResult.Failure::class.java, result)
            assertEquals(NtripFailureKind.STREAM_FAILED, (result as NtripConnectionResult.Failure).failure.kind)
        }
    }

    @Test
    fun `optional gga lines are written to socket output after request`() {
        val socket = FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray())
        val connector = FakeNtripSocketConnector(socket)
        val client = NtripClient(request = defaultRequest(), connector = connector)

        client.connectOnce(ggaLines = listOf("\$GPGGA,1*00", "\$GPGGA,2*00"))

        val output = socket.outputText()
        assertTrue(output.contains("GET /MOUNT HTTP/1.1\r\n"))
        assertTrue(output.contains("\$GPGGA,1*00\r\n"))
        assertTrue(output.contains("\$GPGGA,2*00\r\n"))
    }

    @Test
    fun `reconnect runner exposes retry state transitions with configurable zero delay`() {
        val connector = QueueingNtripSocketConnector(
            FakeNtripSocket(inputBytes = "HTTP/1.1 503 Service Unavailable\r\n\r\n".toByteArray()),
            FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray() + byteArrayOf(0x01, 0x02)),
        )
        val states = mutableListOf<NtripConnectionState>()
        val streamed = ByteArrayOutputStream()
        val client = NtripClient(
            request = defaultRequest(),
            connector = connector,
            reconnectPolicy = NtripReconnectPolicy(maxAttempts = 2, delayMillis = 0),
            delay = { states.add(NtripConnectionState.RECONNECT_WAIT) },
        )

        val result = client.runWithReconnect(
            onState = { states.add(it.state) },
            onRtcmBytes = { streamed.write(it) },
        )

        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertTrue(states.contains(NtripConnectionState.CONNECTING))
        assertTrue(states.contains(NtripConnectionState.AUTHENTICATING))
        assertTrue(states.contains(NtripConnectionState.RECONNECT_WAIT))
        assertTrue(states.contains(NtripConnectionState.STREAMING))
        assertArrayEquals(byteArrayOf(0x01, 0x02), streamed.toByteArray())
    }

    @Test
    fun `unexpected eof after streaming retries instead of stopping corrections`() {
        val connector = QueueingNtripSocketConnector(
            FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray() + byteArrayOf(0x01)),
            FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray() + byteArrayOf(0x02, 0x03)),
        )
        val states = mutableListOf<NtripConnectionState>()
        val streamed = ByteArrayOutputStream()
        val client = NtripClient(
            request = defaultRequest(),
            connector = connector,
            reconnectPolicy = NtripReconnectPolicy(maxAttempts = 2, delayMillis = 0),
        )

        val result = client.runWithReconnect(
            onState = { states.add(it.state) },
            onRtcmBytes = { streamed.write(it) },
        )

        assertInstanceOf(NtripConnectionResult.Completed::class.java, result)
        assertTrue(states.contains(NtripConnectionState.RECONNECT_WAIT))
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), streamed.toByteArray())
    }

    @Test
    fun `cancel closes active socket and stops stream thread`() {
        val socket = BlockingNtripSocket()
        val client = NtripClient(
            request = defaultRequest(),
            connector = FakeNtripSocketConnector(socket),
        )
        val streaming = CountDownLatch(1)
        val thread = Thread {
            client.runWithReconnect(
                onState = {
                    if (it.state == NtripConnectionState.STREAMING) {
                        streaming.countDown()
                    }
                },
            )
        }

        thread.start()
        assertTrue(streaming.await(2, TimeUnit.SECONDS))
        client.cancel()
        thread.join(2_000)

        assertFalse(thread.isAlive)
        assertTrue(socket.closed)
    }

    @Test
    fun `cancel during reconnect delay returns stopped instead of throwing interrupted exception`() {
        val connector = QueueingNtripSocketConnector(
            FakeNtripSocket(inputBytes = "HTTP/1.1 503 Service Unavailable\r\n\r\n".toByteArray()),
            FakeNtripSocket(inputBytes = "ICY 200 OK\r\n\r\n".toByteArray()),
        )
        val states = mutableListOf<NtripConnectionState>()
        val delayStarted = CountDownLatch(1)
        val result = AtomicReference<NtripConnectionResult>()
        val client = NtripClient(
            request = defaultRequest(),
            connector = connector,
            reconnectPolicy = NtripReconnectPolicy(maxAttempts = 2, delayMillis = 5_000),
            delay = {
                delayStarted.countDown()
                Thread.sleep(it)
            },
        )
        val thread = Thread {
            result.set(client.runWithReconnect(onState = { states += it.state }))
        }

        thread.start()
        assertTrue(delayStarted.await(2, TimeUnit.SECONDS))
        client.cancel()
        thread.join(2_000)

        assertFalse(thread.isAlive)
        assertTrue(states.contains(NtripConnectionState.STOPPED))
        assertInstanceOf(NtripConnectionResult.Failure::class.java, result.get())
        assertEquals(NtripFailureKind.CANCELLED, (result.get() as NtripConnectionResult.Failure).failure.kind)
    }

    private fun defaultRequest(): NtripRequest = NtripRequest(
        host = "caster.example",
        port = 2101,
        mountpoint = "MOUNT",
        userAgent = "RtkCollectorTest/1",
    )

    private class FakeNtripSocket private constructor(private val inputFactory: () -> InputStream) : NtripSocket {
        constructor(inputBytes: ByteArray) : this({ ByteArrayInputStream(inputBytes) })
        constructor(input: InputStream) : this({ input })

        private val outputBuffer = ByteArrayOutputStream()

        override val input: InputStream = inputFactory()
        override val output: OutputStream = outputBuffer

        override fun close() = Unit

        fun outputText(): String = outputBuffer.toString(Charsets.US_ASCII.name())
    }

    private class PrefixThenEofInputStream(private val bytes: ByteArray) : InputStream() {
        private var offset = 0
        val bytesConsumed: Int
            get() = offset
        var maxRequestedRead: Int = 0
            private set

        override fun read(): Int = if (offset < bytes.size) bytes[offset++].toInt() and 0xff else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            maxRequestedRead = maxOf(maxRequestedRead, length)
            if (this.offset >= bytes.size) return -1
            val count = minOf(length, bytes.size - this.offset)
            bytes.copyInto(buffer, offset, this.offset, this.offset + count)
            this.offset += count
            return count
        }
    }

    private class FakeNtripSocketConnector(private val socket: NtripSocket) : NtripSocketConnector {
        override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket = socket
    }

    private class TlsInjectedNtripSocketConnector(private val socket: NtripSocket) : NtripSocketConnector {
        var connectedPolicy: NtripEndpointSecurityPolicy? = null

        override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
            connectedPolicy = policy
            return socket
        }
    }

    private class BlockingNtripSocket : NtripSocket {
        private val outputBuffer = ByteArrayOutputStream()
        @Volatile
        var closed: Boolean = false
            private set

        override val input: InputStream = object : InputStream() {
            private val header = "ICY 200 OK\r\n\r\n".toByteArray()
            private var index = 0

            override fun read(): Int {
                if (index < header.size) {
                    return header[index++].toInt() and 0xff
                }
                while (!closed) {
                    Thread.sleep(10)
                }
                return -1
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val first = read()
                if (first == -1) {
                    return -1
                }
                buffer[offset] = first.toByte()
                return 1
            }
        }
        override val output: OutputStream = outputBuffer

        override fun close() {
            closed = true
        }
    }

    private class QueueingNtripSocketConnector(vararg sockets: FakeNtripSocket) : NtripSocketConnector {
        private val sockets = ArrayDeque(sockets.toList())

        override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket = sockets.removeFirst()
    }
}
