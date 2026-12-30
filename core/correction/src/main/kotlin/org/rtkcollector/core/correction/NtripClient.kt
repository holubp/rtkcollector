package org.rtkcollector.core.correction

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class NtripCredentials(
    val username: String,
    val password: String,
) {
    override fun toString(): String = "NtripCredentials(redacted)"
}

enum class NtripProtocolVersion {
    NTRIP_V2,
    NTRIP_V1,
}

const val DEFAULT_NTRIP_USER_AGENT: String = "NTRIP RtkCollector/1.0-RC4"

data class NtripRequest(
    val policy: NtripEndpointSecurityPolicy,
    val mountpoint: String,
    val credentials: NtripCredentials? = null,
    val userAgent: String = DEFAULT_NTRIP_USER_AGENT,
    val protocolVersion: NtripProtocolVersion = NtripProtocolVersion.NTRIP_V2,
) {
    val host: String get() = policy.endpoint.host
    val port: Int get() = policy.endpoint.port
    init {
        require(mountpoint.isNotBlank()) { "NTRIP mountpoint must not be blank" }
        require(userAgent.isNotBlank()) { "NTRIP user agent must not be blank" }
        requireNoCrLf("mountpoint", mountpoint)
        requireNoCrLf("userAgent", userAgent)
    }

    fun render(): String {
        val path = mountpoint.trimStart('/')
        val lines = buildList {
            add(
                when (protocolVersion) {
                    NtripProtocolVersion.NTRIP_V2 -> "GET /$path HTTP/1.1"
                    NtripProtocolVersion.NTRIP_V1 -> "GET /$path HTTP/1.0"
                },
            )
            add("Host: ${policy.endpoint.hostHeader}")
            add("User-Agent: $userAgent")
            add(
                when (protocolVersion) {
                    NtripProtocolVersion.NTRIP_V2 -> "Ntrip-Version: Ntrip/2.0"
                    NtripProtocolVersion.NTRIP_V1 -> "Ntrip-Version: Ntrip/1.0"
                },
            )
            add("Connection: close")
            credentials?.let { add("Authorization: Basic ${basicAuthToken(it)}") }
        }

        return lines.joinToString(separator = "\r\n", postfix = "\r\n\r\n")
    }

    fun toRedactedMetadata(): NtripRedactedMetadata = NtripRedactedMetadata(
        host = host,
        port = port,
        mountpoint = mountpoint.trimStart('/'),
        username = credentials?.username,
        authentication = if (credentials == null) "none" else "basic:redacted",
    )

    fun withProtocolVersion(version: NtripProtocolVersion): NtripRequest =
        copy(protocolVersion = version)

}

data class NtripRedactedMetadata(
    val host: String,
    val port: Int,
    val mountpoint: String,
    val username: String? = null,
    val authentication: String,
)

data class NtripSourcetableRequest(
    val policy: NtripEndpointSecurityPolicy,
    val credentials: NtripCredentials? = null,
    val userAgent: String = DEFAULT_NTRIP_USER_AGENT,
    val protocolVersion: NtripProtocolVersion = NtripProtocolVersion.NTRIP_V2,
) {
    val host: String get() = policy.endpoint.host
    val port: Int get() = policy.endpoint.port
    init {
        require(userAgent.isNotBlank()) { "NTRIP user agent must not be blank" }
        requireNoCrLf("userAgent", userAgent)
    }

    fun render(): String {
        val lines = buildList {
            add(
                when (protocolVersion) {
                    NtripProtocolVersion.NTRIP_V2 -> "GET / HTTP/1.1"
                    NtripProtocolVersion.NTRIP_V1 -> "GET / HTTP/1.0"
                },
            )
            add("Host: ${policy.endpoint.hostHeader}")
            add("User-Agent: $userAgent")
            add(
                when (protocolVersion) {
                    NtripProtocolVersion.NTRIP_V2 -> "Ntrip-Version: Ntrip/2.0"
                    NtripProtocolVersion.NTRIP_V1 -> "Ntrip-Version: Ntrip/1.0"
                },
            )
            add("Connection: close")
            credentials?.let { add("Authorization: Basic ${basicAuthToken(it)}") }
        }

        return lines.joinToString(separator = "\r\n", postfix = "\r\n\r\n")
    }
}

data class NtripSourcetableResult(
    val mountpoints: List<String>,
    val rawText: String,
    val stations: List<StationRow> = NtripSourcetableParser.stations(rawText),
) {
    override fun toString(): String = "NtripSourcetableResult(redacted)"
}

enum class SourcetableFailureKind(val userMessage: String) {
    DNS("Could not resolve the caster address."),
    TIMEOUT("The sourcetable request timed out."),
    REFUSED("The caster refused the connection."),
    TLS("TLS negotiation or verification failed."),
    AUTHENTICATION("The caster rejected the credentials."),
    AUTHORIZATION("The caster denied access to the sourcetable."),
    MALFORMED("The caster returned a malformed sourcetable."),
    INCOMPLETE("The sourcetable response was incomplete."),
    CANCELLED("The sourcetable request was cancelled."),
    STALE_OWNER("The caster changed or its credentials are unavailable."),
    OTHER("The sourcetable request failed."),
}

enum class SourcetableFailureStage { CONNECT, READ }

class SourcetableException(val kind: SourcetableFailureKind, val stage: SourcetableFailureStage) :
    IOException(kind.userMessage)

object NtripSourcetableParser {
    fun stations(sourcetableText: String): List<StationRow> =
        parseStationRows(sourcetableText)

    fun mountpoints(sourcetableText: String): List<String> {
        val seen = linkedSetOf<String>()
        sourcetableText.lineSequence()
            .map(String::trim)
            .filter { it.startsWith("STR;", ignoreCase = true) }
            .mapNotNull { line -> line.split(';').getOrNull(1)?.trim()?.takeIf(String::isNotBlank) }
            .forEach(seen::add)
        return seen.toList()
    }
}

class NtripSourcetableClient(
    private val request: NtripSourcetableRequest,
    private val connector: NtripSocketConnector = JavaNtripSocketConnector(),
) {
    private val cancelled = AtomicBoolean(false)
    private val active = AtomicReference<NtripSocket?>()

    fun cancel() {
        cancelled.set(true)
        runCatching { active.get()?.close() }
    }

    fun fetch(): NtripSourcetableResult {
        var stage = SourcetableFailureStage.CONNECT
        try {
            check(!cancelled.get()) { "Sourcetable request cancelled" }
            return connector.connect(request.policy).use { socket ->
                check(active.compareAndSet(null, socket)) { "Sourcetable request already running" }
                try {
                    check(!cancelled.get()) { "Sourcetable request cancelled" }
                    stage = SourcetableFailureStage.READ
                    socket.output.write(request.render().toByteArray(Charsets.US_ASCII))
                    socket.output.flush()
                    val rawText = readTable(BufferedInputStream(BoundedSourcetableInput(socket.input)))
                    check(!cancelled.get()) { "Sourcetable request cancelled" }
                    if (rawText.lineSequence().count { it.isTableEnd() } != 1) {
                        throw SourcetableException(SourcetableFailureKind.MALFORMED, stage)
                    }
                    if (rawText.lineSequence().filter { it.isNotBlank() }.any { line ->
                            !line.isTableEnd() && !line.startsWith("STR;") &&
                                !line.startsWith("CAS;") && !line.startsWith("NET;")
                        }) throw SourcetableException(SourcetableFailureKind.MALFORMED, stage)
                    val lines = rawText.lineSequence().filter { it.startsWith("STR;", ignoreCase = true) }.toList()
                    if (lines.any { NtripSourcetableParser.stations(it).size != 1 }) {
                        throw SourcetableException(SourcetableFailureKind.MALFORMED, stage)
                    }
                    val stations = NtripSourcetableParser.stations(rawText)
                    NtripSourcetableResult(stations.map { it.mountpoint }, rawText, stations)
                } finally {
                    active.compareAndSet(socket, null)
                }
            }
        } catch (exception: Exception) {
            if (cancelled.get()) throw SourcetableException(SourcetableFailureKind.CANCELLED, stage)
            if (exception is SourcetableException) throw exception
            val causes = generateSequence<Throwable>(exception) { it.cause }.take(8).toList()
            val kind = when {
                causes.any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException } -> SourcetableFailureKind.TLS
                causes.any { it is java.net.UnknownHostException } -> SourcetableFailureKind.DNS
                causes.any { it is java.net.SocketTimeoutException } -> SourcetableFailureKind.TIMEOUT
                causes.any { it is java.net.ConnectException } -> SourcetableFailureKind.REFUSED
                exception is java.io.EOFException -> SourcetableFailureKind.INCOMPLETE
                exception is InvalidNtripFraming -> SourcetableFailureKind.MALFORMED
                else -> SourcetableFailureKind.OTHER
            }
            throw SourcetableException(kind, stage)
        }
    }

    private fun readTable(input: InputStream): String {
        val status = input.tableLine(MAX_HEADER_BYTES)?.trim()?.split(Regex("[ \\t]+")).orEmpty()
        val classic = status.firstOrNull().equals("SOURCETABLE", ignoreCase = true)
        if (status.isEmpty()) throw SourcetableException(SourcetableFailureKind.INCOMPLETE, SourcetableFailureStage.READ)
        if (classic || status.firstOrNull() in setOf("HTTP/1.0", "HTTP/1.1")) {
            when (status.getOrNull(1)) {
                "401" -> throw SourcetableException(SourcetableFailureKind.AUTHENTICATION, SourcetableFailureStage.READ)
                "403" -> throw SourcetableException(SourcetableFailureKind.AUTHORIZATION, SourcetableFailureStage.READ)
            }
        }
        if (status.getOrNull(1) != "200" || !(classic || status.first() in setOf("HTTP/1.0", "HTTP/1.1"))) {
            throw InvalidNtripFraming("Caster did not return a successful sourcetable status")
        }
        val framing = mutableMapOf<String, String>()
        var headerBytes = status.sumOf(String::length) + status.size + 2
        var firstRow: String? = null
        while (true) {
            val line = input.tableLine(MAX_HEADER_BYTES - headerBytes)
                ?: throw java.io.EOFException("Incomplete sourcetable headers")
            if (line.isEmpty()) break
            // Some Rev1 casters place the first table row directly after the status line.
            if (classic && (line.substringBefore(';').uppercase(java.util.Locale.ROOT) in setOf("STR", "CAS", "NET") ||
                        line.isTableEnd())) {
                firstRow = line
                break
            }
            val separator = line.indexOf(':')
            if (separator <= 0) throw InvalidNtripFraming("Invalid sourcetable header")
            val name = line.substring(0, separator).trim().lowercase(java.util.Locale.ROOT)
            if (name == "content-length" || name == "transfer-encoding") {
                if (framing.put(name, line.substring(separator + 1).trim()) != null) {
                    throw InvalidNtripFraming("Duplicate sourcetable framing header")
                }
            }
            headerBytes += line.length + 2
        }

        val transfer = framing["transfer-encoding"]
        val length = framing["content-length"]
        val body = when {
            transfer != null -> {
                if (firstRow != null || length != null || !transfer.equals("chunked", ignoreCase = true)) {
                    throw InvalidNtripFraming("Unsupported sourcetable transfer encoding")
                }
                val output = ByteArrayOutputStream()
                streamNtripChunks(input, cancelled::get, requireTerminator = true) { output.write(it) }
                output.toString(Charsets.ISO_8859_1.name())
            }
            length != null -> {
                val count = length.toIntOrNull()?.takeIf { it in 0..MAX_SOURCETABLE_BYTES && length.all(Char::isDigit) }
                    ?: throw InvalidNtripFraming("Invalid sourcetable content length")
                if (firstRow != null) throw InvalidNtripFraming("Invalid framed sourcetable")
                val bytes = ByteArray(count)
                var index = 0
                while (index < bytes.size) {
                    val read = input.read(bytes, index, bytes.size - index)
                    if (read <= 0) throw java.io.EOFException("Sourcetable ended before declared content length")
                    index += read
                }
                bytes.toString(Charsets.ISO_8859_1)
            }
            else -> buildString {
                var line = firstRow ?: input.tableLine(MAX_SOURCETABLE_BYTES)
                while (line != null && !cancelled.get()) {
                    appendLine(line)
                    if (line.isTableEnd()) break
                    line = input.tableLine(MAX_SOURCETABLE_BYTES)
                }
            }
        }
        if (body.lineSequence().lastOrNull { it.isNotBlank() }?.isTableEnd() != true) {
            throw java.io.EOFException("Sourcetable terminator is missing")
        }
        return body
    }

    private companion object {
        const val MAX_SOURCETABLE_BYTES = 1024 * 1024
        const val MAX_HEADER_BYTES = 64 * 1024

        fun String.isTableEnd() = trim().equals("ENDSOURCETABLE", ignoreCase = true)

        fun InputStream.tableLine(limit: Int): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val byte = read()
                if (byte < 0 && bytes.size() == 0) return null
                if (byte < 0) throw java.io.EOFException("Sourcetable line ended unexpectedly")
                if (byte == '\n'.code) {
                    return bytes.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r")
                }
                if (bytes.size() >= limit) throw InvalidNtripFraming("Sourcetable line exceeds the limit")
                bytes.write(byte)
            }
        }

        class BoundedSourcetableInput(private val input: InputStream) : InputStream() {
            private var remaining = MAX_SOURCETABLE_BYTES

            override fun read(): Int {
                if (remaining <= 0) throw InvalidNtripFraming("Sourcetable exceeds 1 MiB")
                return input.read().also { if (it >= 0) remaining-- }
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (remaining <= 0) throw InvalidNtripFraming("Sourcetable exceeds 1 MiB")
                return input.read(bytes, offset, minOf(remaining, length)).also { if (it > 0) remaining -= it }
            }
        }
    }
}

interface NtripSocket : Closeable {
    val input: InputStream
    val output: OutputStream
}

private fun basicAuthToken(credentials: NtripCredentials): String {
    val rawCredentials = "${credentials.username}:${credentials.password}".toByteArray(Charsets.UTF_8)
    return Base64.getEncoder().encodeToString(rawCredentials)
}

private fun requireNoCrLf(label: String, value: String) {
    require('\r' !in value && '\n' !in value) { "NTRIP $label must not contain CR/LF characters" }
}

interface NtripSocketConnector {
    fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket
}

class JavaNtripSocketConnector internal constructor(
    private val systemSocketFactory: SSLSocketFactory,
    private val rawSocketFactory: () -> Socket = ::Socket,
) : NtripSocketConnector {
    constructor() : this(SSLSocketFactory.getDefault() as SSLSocketFactory)
    private fun connectPlaintext(host: String, port: Int): NtripSocket {
        val socket = connectTcp(host, port)
        try {
            return object : NtripSocket {
                override val input: InputStream = socket.getInputStream()
                override val output: OutputStream = socket.getOutputStream()

                override fun close() {
                    socket.close()
                }
            }
        } catch (exception: Exception) {
            socket.close()
            throw exception
        }
    }

    private fun connectTcp(host: String, port: Int): Socket {
        val socket = rawSocketFactory()
        try {
            socket.connect(InetSocketAddress(host, port), DEFAULT_CONNECT_TIMEOUT_MILLIS)
            socket.soTimeout = DEFAULT_SOCKET_TIMEOUT_MILLIS
            return socket
        } catch (exception: Exception) {
            socket.close()
            throw exception
        }
    }

    override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
        val host = policy.endpoint.host
        val port = policy.endpoint.port
        if (policy.transport == NtripTransportMode.PLAINTEXT) {
            return connectPlaintext(host, port)
        }
        val rawSocket = connectTcp(host, port)
        try {
            val socket = (systemSocketFactory.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                soTimeout = DEFAULT_SOCKET_TIMEOUT_MILLIS
                enabledProtocols = supportedProtocols.filter { protocol ->
                    protocol == "TLSv1.2" || protocol == "TLSv1.3"
                }.also { require(it.isNotEmpty()) { "TLS 1.2 or newer is unavailable" } }.toTypedArray()
                sslParameters = sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                    serverNames = policy.endpoint.sniName?.let { listOf(SNIHostName(it)) } ?: emptyList()
                }
                startHandshake()
                require(session.protocol == "TLSv1.2" || session.protocol == "TLSv1.3") {
                    "NTRIP TLS negotiated an unsupported protocol"
                }
            }
            return object : NtripSocket {
                override val input: InputStream = socket.inputStream
                override val output: OutputStream = socket.outputStream

                override fun close() {
                    socket.close()
                }
            }
        } catch (exception: Exception) {
            rawSocket.close()
            throw exception
        }
    }

    private companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS = 15_000
        const val DEFAULT_SOCKET_TIMEOUT_MILLIS = 15_000
    }
}

data class NtripReconnectPolicy(
    val maxAttempts: Int = 1,
    val delayMillis: Long = 1_000,
) {
    init {
        require(maxAttempts >= 1) { "NTRIP reconnect maxAttempts must be at least 1" }
        require(delayMillis >= 0) { "NTRIP reconnect delayMillis must not be negative" }
    }
}

enum class NtripFailureKind {
    CONNECT_FAILED,
    TLS_FAILED,
    CANCELLED,
    EMPTY_RESPONSE,
    SOURCETABLE_RESPONSE,
    AUTHENTICATION_FAILED,
    AUTHORIZATION_FAILED,
    UNSUPPORTED_RESPONSE,
    STREAM_FAILED,
    DIAL_OWNERSHIP_FAILED,
}

data class NtripFailure(
    val kind: NtripFailureKind,
    val message: String,
    val state: NtripConnectionState,
    val cause: Throwable? = null,
    val physicalAttempt: Long? = null,
)

sealed class NtripConnectionResult {
    data class Completed(val bytesRead: Long, val physicalAttempt: Long? = null) : NtripConnectionResult()
    data class Failure(val failure: NtripFailure) : NtripConnectionResult()
}

/** A physical connection owns its events and bytes until close has completed. */
interface CorrectionDialLifecycle {
    fun beginDial(): Long
    fun onStatus(generation: Long, status: CorrectionStatus) {}
    fun onPayload(generation: Long, bytes: ByteArray)
    /** Typed physical outcome before teardown; null denotes end-of-stream, not usable progress. */
    fun onOutcome(generation: Long, failure: NtripFailureKind?) {}
    fun endDial(generation: Long)
}

class NtripClient(
    private val request: NtripRequest,
    private val connector: NtripSocketConnector = JavaNtripSocketConnector(),
    private val reconnectPolicy: NtripReconnectPolicy = NtripReconnectPolicy(),
    private val delay: (Long) -> Unit = { Thread.sleep(it) },
    private val dialLifecycle: CorrectionDialLifecycle? = null,
    private val authorizeDial: () -> Boolean = { true },
) {
    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var activeSocket: SocketOwner? = null
    @Volatile
    private var reconnectDelayThread: Thread? = null

    fun cancel() {
        cancelled.set(true)
        runCatching { activeSocket?.close() }
        reconnectDelayThread?.interrupt()
    }

    fun connectOnce(
        ggaLines: Iterable<String> = emptyList(),
        onState: (CorrectionStatus) -> Unit = {},
        onRtcmBytes: (ByteArray) -> Unit = {},
    ): NtripConnectionResult = connectWithCompatibility(ggaLines, onState, onRtcmBytes)

    /** A probe never opens a compatibility socket or performs reconnects. */
    fun probeOnce(
        ggaLines: Iterable<String> = emptyList(),
        onState: (CorrectionStatus) -> Unit = {},
    ): NtripConnectionResult = dial(request, ggaLines, onState, {})

    private fun connectWithCompatibility(
        ggaLines: Iterable<String>,
        onState: (CorrectionStatus) -> Unit,
        onRtcmBytes: (ByteArray) -> Unit,
    ): NtripConnectionResult {
        val first = dial(request, ggaLines, onState, onRtcmBytes)
        if (first !is NtripConnectionResult.Failure || !request.shouldTryCompatibilityFallback(first.failure)) return first
        return dial(request.withProtocolVersion(NtripProtocolVersion.NTRIP_V1), ggaLines, onState, onRtcmBytes)
    }

    @Synchronized
    private fun dial(
        activeRequest: NtripRequest,
        ggaLines: Iterable<String>,
        onState: (CorrectionStatus) -> Unit,
        onRtcmBytes: (ByteArray) -> Unit,
    ): NtripConnectionResult {
        if (cancelled.get()) {
            onState(CorrectionStatus(NtripConnectionState.STOPPED))
            return stoppedBeforeConnection()
        }
        if (activeSocket != null || dialBlocked) return ownershipFailure(onState)
        val generation = try {
            check(authorizeDial()) { "Correction caster binding changed." }
            dialLifecycle?.beginDial()
        } catch (_: Exception) {
            return ownershipFailure(onState)
        }
        fun state(status: CorrectionStatus) {
            if (generation != null) dialLifecycle?.onStatus(generation, status)
            onState(status)
        }
        fun bytes(payload: ByteArray) {
            if (generation != null) dialLifecycle?.onPayload(generation, payload)
            onRtcmBytes(payload)
        }
        fun attempt(): NtripConnectionResult {
            state(CorrectionStatus(NtripConnectionState.CONNECTING))
            // Preparing a durable journal boundary can wait on storage. Check the
            // same owner again before opening anything, not just before sending auth.
            if (cancelled.get()) return stoppedBeforeConnection()
            if (!authorizeDial()) return ownershipFailure(::state)
            val owner = try {
                SocketOwner(connector.connect(activeRequest.policy)).also { activeSocket = it }
            } catch (exception: Exception) {
                val tlsError = ntripTlsFailureMessage(exception)
                return failure(
                    kind = if (tlsError != null) NtripFailureKind.TLS_FAILED else NtripFailureKind.CONNECT_FAILED,
                    state = NtripConnectionState.CONNECTING,
                    message = tlsError ?: "Failed to connect to NTRIP caster ${activeRequest.host}:${activeRequest.port}",
                    onState = ::state,
                )
            }
            val socket = owner.socket
            if (cancelled.get()) return stoppedBeforeConnection()
            if (!authorizeDial()) return ownershipFailure(::state)
            return try {
                writeRequestAndGga(socket.output, activeRequest, ggaLines)
                state(CorrectionStatus(NtripConnectionState.AUTHENTICATING))
                val header = readHeader(socket.input)
                val accepted = evaluateHeader(header.text)
                if (accepted != null) {
                    state(CorrectionStatus(accepted.state, lastError = accepted.message))
                    return NtripConnectionResult.Failure(accepted)
                }

                state(CorrectionStatus(NtripConnectionState.STREAMING))
                val bytesRead = if (header.isChunkedTransferEncoding()) {
                    streamChunkedPayload(header.payload, socket.input, ::bytes)
                } else {
                    streamPayload(header.payload, socket.input, ::bytes)
                }
                NtripConnectionResult.Completed(bytesRead)
            } catch (_: Exception) {
                if (cancelled.get()) stoppedBeforeConnection() else failure(
                    kind = NtripFailureKind.STREAM_FAILED,
                    state = NtripConnectionState.STREAMING,
                    message = "NTRIP stream failed",
                    onState = ::state,
                )
            }
        }
        val result = try {
            attempt()
        } catch (_: Exception) {
            ownershipFailure {}
        }
        if (generation != null && !cancelled.get()) {
            runCatching { dialLifecycle?.onOutcome(generation, (result as? NtripConnectionResult.Failure)?.failure?.kind) }
        }
        // Only a result returned from this owned dial can name its outcome.
        // A failure transferring ownership in finishDial remains uncorrelated.
        val ownedResult = if (generation == null) result else when (result) {
            is NtripConnectionResult.Failure ->
                NtripConnectionResult.Failure(result.failure.copy(physicalAttempt = generation))
            is NtripConnectionResult.Completed -> result.copy(physicalAttempt = generation)
        }
        return finishDial(generation, ownedResult, onState)
    }

    private var dialBlocked = false

    private fun finishDial(generation: Long?, result: NtripConnectionResult, onState: (CorrectionStatus) -> Unit): NtripConnectionResult {
        return try {
            activeSocket?.close()
            activeSocket = null
            if (generation != null) dialLifecycle?.endDial(generation)
            result
        } catch (_: Exception) {
            dialBlocked = true
            ownershipFailure(onState)
        }
    }

    private fun ownershipFailure(onState: (CorrectionStatus) -> Unit) = failure(
        NtripFailureKind.DIAL_OWNERSHIP_FAILED, NtripConnectionState.STOPPED,
        "NTRIP correction connection could not transfer ownership.", onState = onState,
    )

    private class SocketOwner(val socket: NtripSocket) {
        private var closed = false
        @Synchronized fun close() {
            if (!closed) {
                socket.close()
                closed = true
            }
        }
    }

    fun runWithReconnect(
        ggaLines: Iterable<String> = emptyList(),
        onState: (CorrectionStatus) -> Unit = {},
        onRtcmBytes: (ByteArray) -> Unit = {},
        initialProofAccepted: (() -> Boolean)? = null,
    ): NtripConnectionResult {
        var lastFailure: NtripConnectionResult.Failure? = null
        repeat(reconnectPolicy.maxAttempts) { attemptIndex ->
            if (cancelled.get()) {
                onState(CorrectionStatus(NtripConnectionState.STOPPED, lastError = lastFailure?.failure?.message))
                return lastFailure ?: stoppedBeforeConnection()
            }
            val isTentative = attemptIndex == 0 && initialProofAccepted != null
            val result = if (isTentative) probeOnce(ggaLines = ggaLines, onState = onState)
                else connectOnce(ggaLines = ggaLines, onState = onState, onRtcmBytes = onRtcmBytes)
            if (isTentative && initialProofAccepted?.invoke() != true) {
                val rejected = result as? NtripConnectionResult.Failure ?: NtripConnectionResult.Failure(
                    NtripFailure(kind = NtripFailureKind.STREAM_FAILED, state = NtripConnectionState.STOPPED,
                        message = "The correction connection ended before it proved a usable stream."),
                )
                onState(CorrectionStatus(NtripConnectionState.STOPPED, lastError = rejected.failure.message))
                return rejected
            }
            when (result) {
                is NtripConnectionResult.Completed -> {
                    if (attemptIndex < reconnectPolicy.maxAttempts - 1 && !cancelled.get()) {
                        lastFailure = NtripConnectionResult.Failure(
                            NtripFailure(
                                kind = NtripFailureKind.STREAM_FAILED,
                                state = NtripConnectionState.STREAMING,
                                message = "NTRIP stream ended unexpectedly after ${result.bytesRead} bytes",
                                physicalAttempt = result.physicalAttempt,
                            ),
                        )
                        onState(
                            CorrectionStatus(
                                NtripConnectionState.RECONNECT_WAIT,
                                lastError = "NTRIP stream ended unexpectedly after ${result.bytesRead} bytes",
                                failureAttempt = result.physicalAttempt,
                            ),
                        )
                        try {
                            waitBeforeReconnect(reconnectPolicy.delayMillis)
                        } catch (exception: InterruptedException) {
                            Thread.currentThread().interrupt()
                            onState(CorrectionStatus(NtripConnectionState.STOPPED))
                            return cancelledResult(exception)
                        }
                        return@repeat
                    }
                    onState(CorrectionStatus(NtripConnectionState.STOPPED))
                    return result
                }
                is NtripConnectionResult.Failure -> {
                    lastFailure = result
                    if (!result.failure.isRetryable()) {
                        onState(CorrectionStatus(NtripConnectionState.STOPPED, lastError = result.failure.message))
                        return result
                    }
                    if (attemptIndex < reconnectPolicy.maxAttempts - 1) {
                        onState(CorrectionStatus(NtripConnectionState.RECONNECT_WAIT, lastError = result.failure.message,
                            failureAttempt = result.failure.physicalAttempt))
                        try {
                            waitBeforeReconnect(reconnectPolicy.delayMillis)
                        } catch (exception: InterruptedException) {
                            Thread.currentThread().interrupt()
                            onState(CorrectionStatus(NtripConnectionState.STOPPED))
                            return cancelledResult(exception)
                        }
                    }
                }
            }
        }

        onState(CorrectionStatus(NtripConnectionState.STOPPED, lastError = lastFailure?.failure?.message))
        return lastFailure ?: NtripConnectionResult.Failure(
            NtripFailure(
                kind = NtripFailureKind.CONNECT_FAILED,
                state = NtripConnectionState.STOPPED,
                message = "NTRIP client stopped without attempting a connection",
            ),
        )
    }

    private fun waitBeforeReconnect(delayMillis: Long) {
        val currentThread = Thread.currentThread()
        reconnectDelayThread = currentThread
        try {
            if (!cancelled.get()) {
                delay(delayMillis)
            }
        } finally {
            if (reconnectDelayThread === currentThread) {
                reconnectDelayThread = null
            }
        }
    }

    private fun writeRequestAndGga(output: OutputStream, activeRequest: NtripRequest, ggaLines: Iterable<String>) {
        output.write(activeRequest.render().toByteArray(Charsets.US_ASCII))
        ggaLines.forEach { line ->
            output.write(line.trimEnd('\r', '\n').toByteArray(Charsets.US_ASCII))
            output.write(CRLF)
        }
        output.flush()
    }

    private fun readHeader(input: InputStream): NtripHeader {
        val bytes = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val next = input.read()
            if (next == -1) {
                if (bytes.size() == 0) {
                    return NtripHeader(text = "", payload = ByteArray(0))
                }
                break
            }

            if (bytes.size() >= MAX_HEADER_BYTES) {
                error("NTRIP response headers exceed the configured limit")
            }
            bytes.write(next)
            matched = if (next.toByte() == HEADER_TERMINATOR[matched]) matched + 1 else if (next == '\r'.code) 1 else 0
            if (matched == HEADER_TERMINATOR.size) break
        }

        val headerBytes = bytes.toByteArray()
        return NtripHeader(text = headerBytes.toString(Charsets.ISO_8859_1), payload = ByteArray(0))
    }

    private fun evaluateHeader(headerText: String): NtripFailure? {
        val firstLine = headerText.lineSequence().firstOrNull().orEmpty()
        return when {
            firstLine.isBlank() -> NtripFailure(
                kind = NtripFailureKind.EMPTY_RESPONSE,
                state = NtripConnectionState.AUTHENTICATING,
                message = "NTRIP caster returned an empty response",
            )
            firstLine.startsWith("SOURCETABLE", ignoreCase = true) -> NtripFailure(
                kind = NtripFailureKind.SOURCETABLE_RESPONSE,
                state = NtripConnectionState.AUTHENTICATING,
                message = "NTRIP caster returned a sourcetable instead of an RTCM stream",
            )
            firstLine.startsWith("ICY 200", ignoreCase = true) -> null
            firstLine.startsWith("HTTP/", ignoreCase = true) && firstLine.contains(" 200 ") -> null
            firstLine.startsWith("HTTP/", ignoreCase = true) && firstLine.contains(" 401 ") -> NtripFailure(
                kind = NtripFailureKind.AUTHENTICATION_FAILED,
                state = NtripConnectionState.AUTHENTICATING,
                message = "NTRIP caster rejected credentials",
            )
            firstLine.startsWith("HTTP/", ignoreCase = true) && firstLine.contains(" 403 ") -> NtripFailure(
                kind = NtripFailureKind.AUTHORIZATION_FAILED,
                state = NtripConnectionState.AUTHENTICATING,
                message = "NTRIP caster denied access to mountpoint",
            )
            else -> NtripFailure(
                kind = NtripFailureKind.UNSUPPORTED_RESPONSE,
                state = NtripConnectionState.AUTHENTICATING,
                message = if (firstLine.startsWith("HTTP/", ignoreCase = true) && firstLine.contains(" 505 ")) {
                    "NTRIP caster response is not ICY 200 or HTTP 200 (HTTP 505)"
                } else if (firstLine.contains("Version", ignoreCase = true)) {
                    "NTRIP caster response indicates protocol Version incompatibility"
                } else {
                    "NTRIP caster response is not ICY 200 or HTTP 200"
                },
            )
        }
    }

    private fun streamPayload(
        initialPayload: ByteArray,
        input: InputStream,
        onRtcmBytes: (ByteArray) -> Unit,
    ): Long {
        var bytesRead = 0L
        if (initialPayload.isNotEmpty()) {
            onRtcmBytes(initialPayload)
            bytesRead += initialPayload.size
        }

        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (!cancelled.get()) {
            val count = input.read(buffer)
            if (count == -1) break
            val chunk = buffer.copyOf(count)
            onRtcmBytes(chunk)
            bytesRead += count
        }
        return bytesRead
    }

    private fun streamChunkedPayload(
        initialPayload: ByteArray,
        input: InputStream,
        onRtcmBytes: (ByteArray) -> Unit,
    ): Long {
        require(initialPayload.isEmpty()) { "Chunked NTRIP response unexpectedly included payload bytes with headers." }
        return streamNtripChunks(input, cancelled::get, requireTerminator = false, onRtcmBytes)
    }

    private fun stoppedBeforeConnection(): NtripConnectionResult.Failure =
        NtripConnectionResult.Failure(
            NtripFailure(
                kind = NtripFailureKind.CANCELLED,
                state = NtripConnectionState.STOPPED,
                message = "NTRIP client was cancelled before connection completed",
            ),
        )

    private fun NtripRequest.shouldTryCompatibilityFallback(failure: NtripFailure): Boolean =
        protocolVersion == NtripProtocolVersion.NTRIP_V2 &&
            failure.kind == NtripFailureKind.UNSUPPORTED_RESPONSE &&
            (failure.message.contains("(HTTP 505)") || failure.message.contains("protocol Version incompatibility"))

    private fun NtripFailure.isRetryable(): Boolean =
        kind !in setOf(
            NtripFailureKind.CANCELLED,
            NtripFailureKind.TLS_FAILED,
            NtripFailureKind.AUTHENTICATION_FAILED,
            NtripFailureKind.AUTHORIZATION_FAILED,
            NtripFailureKind.DIAL_OWNERSHIP_FAILED,
        )

    private fun cancelledResult(cause: Throwable? = null): NtripConnectionResult.Failure =
        NtripConnectionResult.Failure(
            NtripFailure(
                kind = NtripFailureKind.CANCELLED,
                state = NtripConnectionState.STOPPED,
                message = "NTRIP client was cancelled",
                cause = cause,
            ),
        )

    private fun failure(
        kind: NtripFailureKind,
        state: NtripConnectionState,
        message: String,
        cause: Throwable? = null,
        onState: (CorrectionStatus) -> Unit,
    ): NtripConnectionResult.Failure {
        onState(CorrectionStatus(state, lastError = message))
        return NtripConnectionResult.Failure(NtripFailure(kind = kind, message = message, state = state, cause = cause))
    }

    private data class NtripHeader(
        val text: String,
        val payload: ByteArray,
    ) {
        fun isChunkedTransferEncoding(): Boolean =
            text.lineSequence().any { line ->
                line.substringBefore(':').equals("Transfer-Encoding", ignoreCase = true) &&
                    line.substringAfter(':', "").split(',').any { value ->
                        value.trim().equals("chunked", ignoreCase = true)
                    }
            }
    }

    private companion object {
        val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
        val HEADER_TERMINATOR = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        const val DEFAULT_BUFFER_SIZE = 4096
        const val MAX_HEADER_BYTES = 64 * 1024
    }
}

private class InvalidNtripFraming(message: String) : IllegalStateException(message)

private fun streamNtripChunks(
    input: InputStream,
    cancelled: () -> Boolean,
    requireTerminator: Boolean,
    onRtcmBytes: (ByteArray) -> Unit,
): Long {
    val buffer = ByteArray(4096)
    var bytesRead = 0L
    while (!cancelled()) {
        val sizeLine = input.readAsciiLine(MAX_CHUNK_METADATA_LINE_BYTES)
            ?: if (requireTerminator) throw java.io.EOFException("NTRIP chunk body ended before its terminator") else break
        val sizeText = sizeLine
            .substringBefore(';')
            .trim()
        val chunkSize = sizeText.takeIf { it.isNotEmpty() && it.all { c -> c.digitToIntOrNull(16) != null } }
            ?.toLongOrNull(radix = 16) ?: throw InvalidNtripFraming("Invalid chunk size in NTRIP stream")
        if (chunkSize == 0L) {
            input.discardChunkTrailers()
            break
        }
        bytesRead += input.readChunkPayload(chunkSize, buffer, cancelled, onRtcmBytes)
        if (cancelled()) break
        input.expectCrLf()
    }
    return bytesRead
}

private fun InputStream.readAsciiLine(maxBytes: Int): String? {
    val line = ByteArrayOutputStream()
    var previous = -1
    var bytesRead = 0
    while (true) {
        val next = read()
        if (next == -1) {
            if (line.size() == 0 && previous == -1) return null
            throw java.io.EOFException("NTRIP chunk metadata line ended unexpectedly")
        }
        bytesRead++
        if (bytesRead > maxBytes) throw InvalidNtripFraming("NTRIP chunk metadata line exceeds the configured limit")
        if (previous == '\r'.code && next == '\n'.code) {
            val bytes = line.toByteArray()
            return bytes.copyOf(bytes.size - 1).toString(Charsets.US_ASCII)
        }
        line.write(next)
        previous = next
    }
}

private fun InputStream.discardChunkTrailers() {
    var totalBytes = 0
    while (true) {
        val line = readAsciiLine(MAX_CHUNK_METADATA_LINE_BYTES)
            ?: throw java.io.EOFException("NTRIP chunk trailers ended unexpectedly")
        totalBytes += line.toByteArray(Charsets.US_ASCII).size + 2
        if (totalBytes > MAX_CHUNK_TRAILERS_BYTES) {
            throw InvalidNtripFraming("NTRIP chunk trailers exceed the configured limit")
        }
        if (line.isEmpty()) return
    }
}

private fun InputStream.readChunkPayload(
    byteCount: Long,
    buffer: ByteArray,
    cancelled: () -> Boolean,
    onRtcmBytes: (ByteArray) -> Unit,
): Long {
    var remaining = byteCount
    var bytesRead = 0L
    while (remaining > 0 && !cancelled()) {
        var count = read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (count == -1) {
            throw java.io.EOFException("NTRIP chunk payload ended unexpectedly")
        }
        if (count == 0) {
            val next = read()
            if (next == -1) throw java.io.EOFException("NTRIP chunk payload ended unexpectedly")
            buffer[0] = next.toByte()
            count = 1
        }
        onRtcmBytes(buffer.copyOf(count))
        remaining -= count
        bytesRead += count
    }
    return bytesRead
}

private fun InputStream.expectCrLf() {
    val cr = read()
    if (cr < 0) throw java.io.EOFException("NTRIP chunk terminator ended unexpectedly")
    if (cr != '\r'.code) throw InvalidNtripFraming("NTRIP chunk was not terminated with CR/LF.")
    val lf = read()
    if (lf < 0) throw java.io.EOFException("NTRIP chunk terminator ended unexpectedly")
    if (lf != '\n'.code) throw InvalidNtripFraming("NTRIP chunk was not terminated with CR/LF.")
}

private const val MAX_CHUNK_METADATA_LINE_BYTES = 8 * 1024
private const val MAX_CHUNK_TRAILERS_BYTES = 64 * 1024
