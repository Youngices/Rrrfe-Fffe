package com.example.clicker

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import kotlinx.coroutines.*

class ClickerService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine by lazy { ClickEngine(this, scope) }
    val zone: TapZoneOverlay by lazy { TapZoneOverlay(this, engine) }

    private var fired = false
    private var longPressJob: Job? = null
    private var doublePressJob: Job? = null
    private var recorder: ((Int?) -> Unit)? = null
    private var recordTimeout: Job? = null
    private var swallowKey = -1

    override fun onServiceConnected() {
        super.onServiceConnected()
        engine.prepare = { zone.prepare(it) }
        engine.onStateChanged = { zone.update(it) }
        instance = this
    }

    // Поворот экрана: останавливаемся и возвращаем кнопку в пределы экрана.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (zone.isShown) {
            zone.hide()
            zone.show()
        } else {
            engine.stop()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        engine.stop()
    }

    override fun onDestroy() {
        zone.hide()
        engine.stop()
        scope.cancel()
        instance = null
        super.onDestroy()
    }

    /** "Записать триггер": ждём клавишу 5 секунд. */
    fun recordTrigger(done: (Int?) -> Unit) {
        finishRecording(null)
        recorder = done
        recordTimeout = scope.launch {
            delay(5000)
            finishRecording(null)
        }
    }

    private fun finishRecording(keyCode: Int?) {
        val done = recorder ?: return
        recorder = null
        recordTimeout?.cancel()
        done(keyCode)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        val isDown = event.action == KeyEvent.ACTION_DOWN
        if (recorder != null && key != KeyEvent.KEYCODE_BACK) {
            if (isDown) {
                swallowKey = key
                finishRecording(key)
            }
            return true
        }
        if (key == swallowKey) {
            if (!isDown) swallowKey = -1
            return true
        }
        val cfg = ConfigStore.load(this)
        if (!cfg.enabled || key != cfg.keyCode) return false
        if (!isDown) {
            onTriggerUp(cfg)
        } else if (event.repeatCount == 0) {
            onTriggerDown(cfg)
        }
        return !cfg.doNotRemap
    }

    private fun onTriggerDown(cfg: ClickerConfig) {
        fired = false
        when (cfg.pressType) {
            PRESS_LONG -> {
                longPressJob = scope.launch {
                    delay(cfg.longPressMs.toLong())
                    fire(cfg)
                }
            }
            PRESS_DOUBLE -> {
                if (doublePressJob?.isActive == true) {
                    doublePressJob?.cancel()
                    fire(cfg)
                }
            }
            else -> fire(cfg)
        }
    }

    private fun onTriggerUp(cfg: ClickerConfig) {
        longPressJob?.cancel()
        if (fired) {
            fired = false
            engine.release(cfg)
        } else if (cfg.pressType == PRESS_LONG) {
            imitate(cfg)
        } else if (cfg.pressType == PRESS_DOUBLE) {
            doublePressJob = scope.launch {
                delay(cfg.doublePressMs.toLong())
                imitate(cfg)
            }
        }
    }

    private fun fire(cfg: ClickerConfig) {
        fired = true
        activate(cfg)
    }

    fun activate(cfg: ClickerConfig) {
        if (cfg.vibrate) buzz(cfg.vibrateMs.toLong())
        if (cfg.toast) Toast.makeText(this, "Nimbus: триггер сработал", Toast.LENGTH_SHORT).show()
        engine.trigger(cfg)
    }

    @Suppress("DEPRECATION")
    private fun buzz(ms: Long) {
        val vibrator = getSystemService(Vibrator::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(ms)
        }
    }

    // Нажатие не стало триггером: возвращаем кнопке громкости обычное действие.
    private fun imitate(cfg: ClickerConfig) {
        if (cfg.doNotRemap) return
        val direction = when (cfg.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
            KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            else -> return
        }
        getSystemService(AudioManager::class.java).adjustVolume(direction, AudioManager.FLAG_SHOW_UI)
    }

    companion object {
        var instance: ClickerService? = null
    }
}
