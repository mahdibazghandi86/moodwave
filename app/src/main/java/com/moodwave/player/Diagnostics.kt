package com.moodwave.player

import android.util.Log

/**
 * Small internal logger. Log calls are wrapped so local JVM unit tests, where
 * android.util.Log is a stub, never fail because of a diagnostics line.
 */
object Diagnostics {
    fun info(tag: String, message: String) {
        runCatching { Log.i(tag, message) }
    }

    fun warn(tag: String, message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.w(tag, message, error) else Log.w(tag, message)
        }
    }

    fun error(tag: String, message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.e(tag, message, error) else Log.e(tag, message)
        }
    }
}
