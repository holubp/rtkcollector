package org.rtkcollector.app.sessions

import java.nio.file.Paths
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/** One registry lease, released only after metadata and every captured child owner finish. */
internal class SessionWriterLease(private val registryLease: Closeable) : Closeable {
    private val lock = Any()
    private var references = 1
    private var rootReleased = false

    fun retain(): Closeable {
        synchronized(lock) {
            check(!rootReleased) { "Session writer ownership is sealed." }
            references++
        }
        val released = AtomicBoolean()
        return Closeable { if (released.compareAndSet(false, true)) release() }
    }

    override fun close() {
        synchronized(lock) {
            if (rootReleased) return
            rootReleased = true
        }
        release()
    }

    private fun release() {
        val last = synchronized(lock) { --references == 0 }
        if (last) registryLease.close()
    }
}

internal class ActiveSessionRegistry {
    private val lock = Any()
    private var activeLocation: String? = null
    private val destructiveOperationLocations = mutableSetOf<String>()
    private val writerLocations = mutableSetOf<String>()

    fun retainWriter(location: String): Closeable {
        val key = normalizedLocation(location)
        synchronized(lock) {
            require(key !in destructiveOperationLocations && writerLocations.add(key)) {
                "Session writers already owned or session maintenance is active."
            }
        }
        val released = AtomicBoolean(false)
        return Closeable { if (released.compareAndSet(false, true)) synchronized(lock) { writerLocations.remove(key) } }
    }

    fun activate(location: String) {
        val key = normalizedLocation(location)
        synchronized(lock) {
            require(key !in destructiveOperationLocations && key !in writerLocations) {
                "Cannot start recording while this session is being changed destructively."
            }
            val current = activeLocation
            require(current == null || current == key) {
                "Another recording session is already active."
            }
            activeLocation = key
        }
    }

    fun deactivate(location: String) {
        val key = normalizedLocation(location)
        synchronized(lock) {
            if (activeLocation == key) activeLocation = null
        }
    }

    fun isActive(location: String): Boolean =
        synchronized(lock) { activeLocation == normalizedLocation(location) }

    fun isAnyActive(): Boolean = synchronized(lock) { activeLocation != null }

    fun requireInactive(location: String, action: String) {
        synchronized(lock) {
            val key = normalizedLocation(location)
            require(activeLocation != key && key !in writerLocations) {
                "Cannot $action while recording or session writers are still finalizing."
            }
        }
    }

    fun requireNoActiveRecording(action: String) {
        require(!isAnyActive()) {
            "Cannot $action while recording. Stop recording first."
        }
    }

    fun <T> withDestructiveOperation(location: String, action: String, block: () -> T): T {
        val key = normalizedLocation(location)
        synchronized(lock) {
            require(activeLocation != key && key !in writerLocations) {
                "Cannot $action the active recording session. Stop recording first."
            }
            require(destructiveOperationLocations.add(key)) {
                "Cannot $action this session because another destructive operation is already in progress."
            }
        }
        return try {
            block()
        } finally {
            synchronized(lock) {
                check(destructiveOperationLocations.remove(key)) {
                    "Destructive operation lease was already released for $key."
                }
            }
        }
    }

    private fun normalizedLocation(location: String): String {
        require(location.isNotBlank()) { "Session location must not be blank." }
        val trimmedLocation = location.trim()
        if (trimmedLocation.startsWith("content://")) return trimmedLocation
        return runCatching {
            Paths.get(trimmedLocation).toAbsolutePath().normalize().toString()
        }.getOrElse { trimmedLocation }
    }
}

internal object ActiveRecordingSessionRegistry {
    private val delegate = ActiveSessionRegistry()
    fun retainWriter(location: String): Closeable = delegate.retainWriter(location)

    fun activate(location: String) = delegate.activate(location)

    fun deactivate(location: String) = delegate.deactivate(location)

    fun isActive(location: String): Boolean = delegate.isActive(location)

    fun isAnyActive(): Boolean = delegate.isAnyActive()

    fun requireInactive(location: String, action: String) = delegate.requireInactive(location, action)

    fun requireNoActiveRecording(action: String) = delegate.requireNoActiveRecording(action)

    fun <T> withDestructiveOperation(location: String, action: String, block: () -> T): T =
        delegate.withDestructiveOperation(location, action, block)
}
