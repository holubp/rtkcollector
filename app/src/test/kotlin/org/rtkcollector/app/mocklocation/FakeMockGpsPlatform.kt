package org.rtkcollector.app.mocklocation

import java.util.concurrent.atomic.AtomicInteger

internal class FakeMockGpsPlatform(private val rejectsDuplicate: Boolean = true) : MockGpsPlatform {
    val calls = mutableListOf<String>()
    val injected = mutableListOf<MockLocationUpdate>()
    val failures = mutableMapOf<String, ArrayDeque<Exception>>()
    var beforeCall: (String) -> Unit = {}
    var afterCall: (String) -> Unit = {}
    var silentlyIgnoreDenied: String? = null
    var beforeAuthorization: () -> Unit = {}
    var allowed = true
    var owner: String? = null
    var nextOwner = "A"
    var enabled = false
    var maxConcurrentCalls = 0
        private set
    private val concurrentCalls = AtomicInteger()

    override fun authorized(): Boolean {
        beforeAuthorization()
        return allowed
    }

    fun fail(operation: String, vararg errors: Exception) {
        failures[operation] = ArrayDeque(errors.toList())
    }

    override fun add() = operation("add", nextOwner) {
        if (owner != null && rejectsDuplicate) throw MockGpsPossibleConflict()
        owner = nextOwner
        enabled = false
    }

    override fun enable() = operation("enable") {
        check(owner != null)
        enabled = true
    }

    override fun disable() = operation("disable") { enabled = false }

    override fun remove() = operation("remove") {
        owner = null
        enabled = false
    }

    override fun publish(update: MockLocationUpdate) = operation("publish") {
        check(enabled)
        injected += update
    }

    private fun operation(name: String, label: String? = owner, body: () -> Unit) {
        val concurrent = concurrentCalls.incrementAndGet()
        try {
            maxConcurrentCalls = maxOf(maxConcurrentCalls, concurrent)
            calls += "$name:$label"
            beforeCall(name)
            if (allowed) {
                failures[name]?.removeFirstOrNull()?.let { throw it }
                body()
            } else if (name != silentlyIgnoreDenied) {
                throw MockGpsNotApplied(SecurityException())
            }
            afterCall(name)
        } finally {
            concurrentCalls.decrementAndGet()
        }
    }
}
