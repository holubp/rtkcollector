package org.rtkcollector.app.sessions

import java.nio.file.Paths
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

internal interface SessionWriterRegistration : Closeable {
    fun markDiagnosticOnly()
}

/** One location lease, with a separate Start fence for metadata and non-diagnostic children. */
internal class SessionWriterLease(private val registryLease: SessionWriterRegistration) : Closeable {
    private val lock = Any()
    private var references = 1
    private var startBlockingReferences = 1
    private var rootReleased = false

    fun retain(): Closeable = retain(blocksStart = true)

    fun retainDiagnostics(): Closeable = retain(blocksStart = false)

    private fun retain(blocksStart: Boolean): Closeable {
        synchronized(lock) {
            check(!rootReleased) { "Session writer ownership is sealed." }
            references++
            if (blocksStart) startBlockingReferences++
        }
        val released = AtomicBoolean()
        return Closeable { if (released.compareAndSet(false, true)) release(blocksStart) }
    }

    override fun close() {
        synchronized(lock) {
            if (rootReleased) return
            rootReleased = true
        }
        release(blocksStart = true)
    }

    private fun release(blocksStart: Boolean) {
        synchronized(lock) {
            if (blocksStart) startBlockingReferences--
            if (--references == 0) {
                registryLease.close()
            } else if (blocksStart && startBlockingReferences == 0) {
                registryLease.markDiagnosticOnly()
            }
        }
    }
}

internal class ActiveSessionRegistry {
    private class WriterOwner(var blocksStart: Boolean = true)

    private val lock = Any()
    private var activeLocation: String? = null
    private val destructiveOperationLocations = mutableSetOf<String>()
    private val writerLocations = mutableMapOf<String, WriterOwner>()

    fun retainWriter(location: String): SessionWriterRegistration {
        val key = normalizedLocation(location)
        val owner = WriterOwner()
        synchronized(lock) {
            require(key !in destructiveOperationLocations && key !in writerLocations) {
                "Session writers already owned or session maintenance is active."
            }
            writerLocations[key] = owner
        }
        return object : SessionWriterRegistration {
            override fun markDiagnosticOnly() {
                synchronized(lock) { owner.blocksStart = false }
            }

            override fun close() {
                synchronized(lock) {
                    if (writerLocations[key] === owner) writerLocations.remove(key)
                }
            }
        }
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
            require(!hasNonDiagnosticWritersLocked()) { "Previous recording files are still finalizing." }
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

    fun hasStartBlockingOwnership(): Boolean = synchronized(lock) {
        activeLocation != null || hasNonDiagnosticWritersLocked()
    }

    private fun hasNonDiagnosticWritersLocked(): Boolean = writerLocations.values.any { it.blocksStart }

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
    fun retainWriter(location: String): SessionWriterRegistration = delegate.retainWriter(location)

    fun activate(location: String) = delegate.activate(location)

    fun deactivate(location: String) = delegate.deactivate(location)

    fun isActive(location: String): Boolean = delegate.isActive(location)

    fun isAnyActive(): Boolean = delegate.isAnyActive()

    fun hasStartBlockingOwnership(): Boolean = delegate.hasStartBlockingOwnership()

    fun requireInactive(location: String, action: String) = delegate.requireInactive(location, action)

    fun requireNoActiveRecording(action: String) = delegate.requireNoActiveRecording(action)

    fun <T> withDestructiveOperation(location: String, action: String, block: () -> T): T =
        delegate.withDestructiveOperation(location, action, block)
}
