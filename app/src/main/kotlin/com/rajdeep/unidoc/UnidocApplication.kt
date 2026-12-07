package com.rajdeep.unidoc

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class UnidocApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Housekeeping off the main thread: finished exports/conversions older than a day and
        // stray camera files (a capture interrupted before it was stored) are temporary.
        Thread {
            val now = System.currentTimeMillis()
            runCatching {
                java.io.File(cacheDir, "exports").listFiles()
                    ?.filter { now - it.lastModified() > 24 * 3_600_000L }
                    ?.forEach { it.deleteRecursively() }
                cacheDir.listFiles { f -> f.name.startsWith("capture_") && now - f.lastModified() > 3_600_000L }
                    ?.forEach { it.delete() }
            }
        }.apply {
            priority = Thread.MIN_PRIORITY
            start()
        }
    }
}
