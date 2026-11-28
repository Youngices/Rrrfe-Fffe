package com.example.clicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.annotation.TargetApi
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlin.coroutines.resume

class ClickEngine(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null
    private var holding = false
    private var liftRequested = false
    var isRunning = false
        private set
    var onStateChanged: (Boolean) -> Unit = {}
    var prepare: (ClickerConfig) -> ClickerConfig? = { it }

    /** Триггер сработал. */
    fun trigger(config: ClickerConfig) {
        if (!isRunning) {
            start(config)
        } else if (config.stopMode != STOP_RELEASED) {
            stop()
        }
    }

    /** Триггер отпущен. */
    fun release(config: ClickerConfig) {
        if (config.stopMode == STOP_RELEASED && (config.repeat || config.holdDown)) stop()
    }

    fun stop() {
        if (holding) {
            liftRequested = true // цикл удержания сам поднимет "палец"
            return
        }
        job?.cancel()
        job = null
        setRunning(false)
    }

    private fun start(config: ClickerConfig) {
        val cfg = prepare(config) ?: return
        holding = cfg.holdDown && !cfg.repeat && Build.VERSION.SDK_INT >= 26
        liftRequested = false
        setRunning(true)
        job = scope.launch {
            val self = coroutineContext[Job]
            try {
                if (holding) holdUntilStopped(cfg) else runActions(cfg)
            } finally {
                if (job === self) {
                    holding = false
                    job = null
                    setRunning(false)
                }
            }
        }
    }

    private suspend fun runActions(cfg: ClickerConfig) {
        // Hold down вместе с повтором задаёт длительность каждого касания.
        val touchMs = (if (cfg.holdDown) cfg.holdMs else TAP_MS).toLong().coerceAtLeast(1L)
        var repeats = 0
        while (true) {
            val startedAt = SystemClock.uptimeMillis()
            var ok = true
            repeat(cfg.times) { ok = dispatch(StrokeDescription(pathTo(cfg), 0L, touchMs)) && ok }
            if (!cfg.repeat || (cfg.repeatLimit > 0 && repeats >= cfg.repeatLimit)) return
            val wait: Long = if (repeats == 0) {
                cfg.repeatDelayMs.toLong()
            } else {
                cfg.repeatEveryMs - (SystemClock.uptimeMillis() - startedAt)
            }
            delay(wait.coerceAtLeast(if (ok) 1L else 100L))
            repeats++
        }
    }

    @TargetApi(26)
    private suspend fun holdUntilStopped(cfg: ClickerConfig) {
        var stroke = StrokeDescription(pathTo(cfg), 0L, SEGMENT_MS, true)
        if (!dispatch(stroke)) return
        while (!liftRequested) {
            stroke = stroke.continueStroke(pathTo(cfg), 0L, SEGMENT_MS, true)
            if (!dispatch(stroke)) return
        }
        dispatch(stroke.continueStroke(pathTo(cfg), 0L, 1L, false))
    }

    private suspend fun dispatch(stroke: StrokeDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val sent = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }
                    override fun onCancelled(g: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!sent && cont.isActive) cont.resume(false)
        }

    private fun pathTo(cfg: ClickerConfig) = Path().apply { moveTo(cfg.x, cfg.y) }

    private fun setRunning(value: Boolean) {
        if (isRunning == value) return
        isRunning = value
        onStateChanged(value)
    }

    private companion object {
        const val TAP_MS = 10
        const val SEGMENT_MS = 50L
    }
}
