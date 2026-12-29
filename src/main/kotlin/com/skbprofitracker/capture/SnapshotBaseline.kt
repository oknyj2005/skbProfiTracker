package com.skbprofitracker.capture

/** A freshly rebuilt baseline cannot produce a difference on its first observation. */
internal class SnapshotBaseline<T : Any> {
    private var current: T? = null
    val initialized: Boolean get() = current != null

    fun advance(next: T?): T? {
        val previous = current
        current = next
        return previous
    }

    fun clear() {
        current = null
    }
}
