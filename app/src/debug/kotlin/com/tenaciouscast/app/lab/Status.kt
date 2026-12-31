package com.tenaciouscast.app.lab

import kotlinx.coroutines.flow.MutableStateFlow

data class Status(
    val service: String = "IDLE",
    val smbSpeed: Double = 0.0,
    val smbBytes: Long = 0,
    val servedBytes: Long = 0,
    val cast: String = "NOT_CONNECTED",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speedTest: String = "-",
    val error: String = "-",
)

/** The service writes the status. The UI only reads it. */
val statusFlow = MutableStateFlow(Status())
