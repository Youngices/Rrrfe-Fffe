package com.example.clicker

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Зона триггера: касание запускает удары, следующее касание останавливает.
 * Перетаскивание переносит зону, долгое нажатие задаёт точку удара.
 * Удержание пальцем невозможно: программный тап отменяет текущее касание.
 */
class TapZoneOverlay(
    private val service: AccessibilityService,
    private val engine: ClickEngine,
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var zone: TextView? = null
    private var picker: View? = null
    private var savedX = -1
    private var savedY = -1

    val isShown get() = zone != null

    fun toggle() {
        if (isShown) hide() else show()
    }

    fun show() {
        if (isShown) return
        val screen = screenSize()
        val size = dp(64)
        if (savedX < 0) {
            savedX = dp(16)
            savedY = screen.y / 4
        }
        val v = TextView(service).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x993700B3.toInt())
                setStroke(dp(2), Color.WHITE)
            }
        }
        val lp = params(size, size)
        lp.x = savedX.coerceIn(0, screen.x - size)
        lp.y = savedY.coerceIn(0, screen.y - size)
        listen(v, lp)
        wm.addView(v, lp)
        zone = v
        update(engine.isRunning)
        toast("Долгое нажатие на зону: выбрать точку удара")
    }

    fun hide() {
        engine.stop()
        removePicker()
        zone?.let { wm.removeView(it) }
        zone = null
    }

    fun update(running: Boolean) {
        zone?.text = if (running) "■" else "▶"
    }

    /** null = стартовать нельзя. */
    fun prepare(cfg: ClickerConfig): ClickerConfig? {
        if (picker != null) return null
        val v = zone ?: return cfg
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val covered = cfg.x.toInt() in loc[0]..(loc[0] + v.width) &&
            cfg.y.toInt() in loc[1]..(loc[1] + v.height)
        if (covered) {
            toast("Отодвиньте зону от точки удара")
            return null
        }
        return cfg
    }

    private fun listen(v: View, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var handled = false
        val longPress = Runnable {
            handled = true
            showPicker()
        }
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    handled = engine.isRunning
                    // Стоп сразу по касанию: следующий тап может отменить это касание.
                    if (handled) engine.stop() else v.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        v.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val screen = screenSize()
                        lp.x = (startX + dx.toInt()).coerceIn(0, screen.x - lp.width)
                        lp.y = (startY + dy.toInt()).coerceIn(0, screen.y - lp.height)
                        savedX = lp.x
                        savedY = lp.y
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPress)
                    if (!dragging && !handled) (service as ClickerService).activate(ConfigStore.load(service))
                }
                MotionEvent.ACTION_CANCEL -> v.removeCallbacks(longPress)
            }
            true
        }
    }

    // Временный экран выбора точки: после одного касания исчезает.
    private fun showPicker() {
        if (picker != null) return
        val v = TextView(service).apply {
            text = "Коснитесь места, куда нужно бить"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(0x66000000)
        }
        v.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                val cfg = ConfigStore.load(service)
                ConfigStore.save(service, cfg.copy(x = ev.rawX, y = ev.rawY))
                removePicker()
                toast("Точка удара сохранена")
            }
            true
        }
        wm.addView(v, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT))
        picker = v
    }

    private fun removePicker() {
        picker?.let { wm.removeView(it) }
        picker = null
    }

    private fun params(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Point {
        val size = Point()
        wm.defaultDisplay.getRealSize(size)
        return size
    }

    private fun toast(text: String) = Toast.makeText(service, text, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()
}
