package com.geomind.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal enum class AlarmPlayback { PLAYING, SYSTEM, DISMISSED }

/** Only one owner may win. A late MediaPlayer callback cannot override dismissal or timeout. */
internal class AlarmPlaybackAttempt {
    private val result = CompletableDeferred<AlarmPlayback>()
    val finished get() = result.isCompleted

    fun finish(outcome: AlarmPlayback) = result.complete(outcome)

    suspend fun await(timeoutMillis: Long = 2_500L): AlarmPlayback =
        withTimeoutOrNull(timeoutMillis) { result.await() } ?: run {
            finish(AlarmPlayback.SYSTEM)
            result.await()
        }
}
