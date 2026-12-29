package com.skbprofitracker.tracker

import com.skbprofitracker.environment.TrackingScope

/** Keeps the source bucket of delayed notifications across region changes. */
internal class PickupHistory<T : Any> {
    private class Mark<T>(val at: Long, val scope: TrackingScope, val target: T?)

    private val marks = ArrayDeque<Mark<T>>()

    fun record(scope: TrackingScope, target: T?, at: Long) {
        val last = marks.lastOrNull()
        if (last != null && last.scope == scope && last.target == target && at - last.at < 1_000L) return
        marks.addLast(Mark(at, scope, target))
        while (marks.size > 1 && at - marks.first().at > 120_000L) marks.removeFirst()
    }

    fun targetAt(scope: TrackingScope, at: Long, fallback: () -> T?): T? {
        for (index in marks.lastIndex downTo 0) {
            val mark = marks[index]
            if (mark.scope == scope && mark.at <= at) return mark.target
        }
        return fallback()
    }

    fun clear() = marks.clear()
}
