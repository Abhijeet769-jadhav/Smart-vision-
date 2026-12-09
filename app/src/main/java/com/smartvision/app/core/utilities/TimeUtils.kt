package com.smartvision.app.core.utilities

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TimeUtils {
    private val hmsFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.US)
    }
    private val isoFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
    }

    fun formatHms(epochMs: Long = System.currentTimeMillis()): String =
        hmsFormat.get()?.format(Date(epochMs)) ?: "00:00:00"

    fun formatIso(epochMs: Long = System.currentTimeMillis()): String =
        isoFormat.get()?.format(Date(epochMs)) ?: ""
}
