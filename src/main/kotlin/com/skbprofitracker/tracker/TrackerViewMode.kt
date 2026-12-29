package com.skbprofitracker.tracker

enum class TrackerViewMode {
    SESSION,
    TOTAL;

    fun next(): TrackerViewMode = if (this == SESSION) TOTAL else SESSION
}
