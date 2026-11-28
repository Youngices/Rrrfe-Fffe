package com.example.clicker

import android.content.Context
import android.view.KeyEvent

// Схема как в Key Mapper: триггер -> действие "тап по экрану" -> опции.
const val PRESS_SHORT = 0
const val PRESS_LONG = 1
const val PRESS_DOUBLE = 2

const val STOP_RELEASED = 0
const val STOP_PRESSED_AGAIN = 1
const val STOP_LIMIT = 2

data class ClickerConfig(
    val x: Float,
    val y: Float,
    val enabled: Boolean = false,
    val keyCode: Int = KeyEvent.KEYCODE_VOLUME_DOWN,
    val pressType: Int = PRESS_SHORT,
    val doNotRemap: Boolean = false,
    val longPressMs: Int = 500,
    val doublePressMs: Int = 300,
    val repeat: Boolean = true,
    val repeatEveryMs: Int = 100,
    val repeatDelayMs: Int = 0,
    val repeatLimit: Int = 0, // 0 = без лимита
    val stopMode: Int = STOP_RELEASED,
    val holdDown: Boolean = false,
    val holdMs: Int = 100,
    val times: Int = 1,
    val vibrate: Boolean = false,
    val vibrateMs: Int = 200,
    val toast: Boolean = false,
)

object ConfigStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("keymap", Context.MODE_PRIVATE)

    fun load(ctx: Context): ClickerConfig {
        val p = prefs(ctx)
        val dm = ctx.resources.displayMetrics
        val d = ClickerConfig(dm.widthPixels / 2f, dm.heightPixels / 2f)
        return ClickerConfig(
            x = p.getFloat("x", d.x),
            y = p.getFloat("y", d.y),
            enabled = p.getBoolean("enabled", d.enabled),
            keyCode = p.getInt("keyCode", d.keyCode),
            pressType = p.getInt("pressType", d.pressType),
            doNotRemap = p.getBoolean("doNotRemap", d.doNotRemap),
            longPressMs = p.getInt("longPressMs", d.longPressMs),
            doublePressMs = p.getInt("doublePressMs", d.doublePressMs),
            repeat = p.getBoolean("repeat", d.repeat),
            repeatEveryMs = p.getInt("repeatEveryMs", d.repeatEveryMs),
            repeatDelayMs = p.getInt("repeatDelayMs", d.repeatDelayMs),
            repeatLimit = p.getInt("repeatLimit", d.repeatLimit),
            stopMode = p.getInt("stopMode", d.stopMode),
            holdDown = p.getBoolean("holdDown", d.holdDown),
            holdMs = p.getInt("holdMs", d.holdMs),
            times = p.getInt("times", d.times),
            vibrate = p.getBoolean("vibrate", d.vibrate),
            vibrateMs = p.getInt("vibrateMs", d.vibrateMs),
            toast = p.getBoolean("toast", d.toast),
        )
    }

    fun save(ctx: Context, c: ClickerConfig) {
        prefs(ctx).edit()
            .putFloat("x", c.x).putFloat("y", c.y)
            .putBoolean("enabled", c.enabled)
            .putInt("keyCode", c.keyCode)
            .putInt("pressType", c.pressType)
            .putBoolean("doNotRemap", c.doNotRemap)
            .putInt("longPressMs", c.longPressMs)
            .putInt("doublePressMs", c.doublePressMs)
            .putBoolean("repeat", c.repeat)
            .putInt("repeatEveryMs", c.repeatEveryMs)
            .putInt("repeatDelayMs", c.repeatDelayMs)
            .putInt("repeatLimit", c.repeatLimit)
            .putInt("stopMode", c.stopMode)
            .putBoolean("holdDown", c.holdDown)
            .putInt("holdMs", c.holdMs)
            .putInt("times", c.times)
            .putBoolean("vibrate", c.vibrate)
            .putInt("vibrateMs", c.vibrateMs)
            .putBoolean("toast", c.toast)
            .apply()
    }
}
