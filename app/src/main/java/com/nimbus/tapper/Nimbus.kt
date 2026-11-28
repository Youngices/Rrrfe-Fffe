package com.nimbus.tapper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.PrintWriter
import java.io.StringWriter

// ---------- Общие настройки ----------

object Cfg {
    const val TRIGGER = "trigger"
    const val ENABLED = "enabled"
    const val INTERVAL = "interval"
    const val FIRST = "first"
    const val SHOW_BTN = "showBtn"
    const val TAP_X = "tapX"
    const val TAP_Y = "tapY"
    const val BTN_X = "btnX"
    const val BTN_Y = "btnY"
    const val CRASH = "crash"

    fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences("nimbus", Context.MODE_PRIVATE)
}

object Shared {
    @Volatile
    var capturing = false
}

// Сохраняет текст ошибки, чтобы показать его в приложении
object CrashLog {
    private var installed = false

    fun install(c: Context) {
        if (installed) return
        installed = true
        val app: Context = c.applicationContext
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                Cfg.prefs(app).edit().putString(Cfg.CRASH, sw.toString().take(6000)).commit()
            } catch (x: Throwable) {
            }
            if (old != null) old.uncaughtException(thread, error)
        }
    }
}

// ---------- Служба доступности: тапы по удержанию клавиши ----------

class NimbusService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val prefs: SharedPreferences by lazy { Cfg.prefs(this) }
    private val wm: WindowManager by lazy {
        getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }
    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private var button: FloatButton? = null
    private var buttonLp: WindowManager.LayoutParams? = null
    private var marker: MarkerView? = null
    private var markerLp: WindowManager.LayoutParams? = null
    private var picker: View? = null

    private var running = false
    private var session = 0
    private var taps = 0
    private var pending: Runnable? = null

    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            handler.post { refreshOverlays() }
        }

    override fun onServiceConnected() {
        super.onServiceConnected()
        CrashLog.install(this)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        refreshOverlays()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
        stopTapping()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    // Триггер: держу клавишу - тапы идут, отпустил - стоп
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (Shared.capturing) return false
        if (!prefs.getBoolean(Cfg.ENABLED, true)) return false
        val trigger = prefs.getInt(Cfg.TRIGGER, KeyEvent.KEYCODE_VOLUME_DOWN)
        if (event.keyCode != trigger) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) startTapping()
        } else if (event.action == KeyEvent.ACTION_UP) {
            stopTapping()
        }
        return true
    }

    // ----- тапы -----

    private fun startTapping() {
        if (running) return
        val x = prefs.getInt(Cfg.TAP_X, -1)
        val y = prefs.getInt(Cfg.TAP_Y, -1)
        if (x < 0 || y < 0) {
            toast("Точка тапа не задана: долго удерживайте плавающую кнопку")
            return
        }
        val lp = buttonLp
        if (button != null && lp != null) {
            val size = dp(52)
            if (x >= lp.x && x <= lp.x + size && y >= lp.y && y <= lp.y + size) {
                toast("Кнопка закрывает точку тапа, сдвиньте её")
                return
            }
        }
        running = true
        session++
        taps = 0
        button?.active = true
        tapOnce(session)
    }

    private fun stopTapping() {
        running = false
        session++
        val p = pending
        if (p != null) handler.removeCallbacks(p)
        pending = null
        button?.active = false
    }

    private fun tapOnce(s: Int) {
        if (!running || s != session) return
        val x = prefs.getInt(Cfg.TAP_X, -1).toFloat()
        val y = prefs.getInt(Cfg.TAP_Y, -1).toFloat()
        try {
            val path = Path()
            path.moveTo(x, y)
            val stroke = GestureDescription.StrokeDescription(path, 0L, 10L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    next(s)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    next(s)
                }
            }
            val ok = dispatchGesture(gesture, callback, null)
            if (!ok) {
                stopTapping()
                toast("Не удалось выполнить тап")
            }
        } catch (e: Exception) {
            stopTapping()
            toast("Ошибка тапа: " + e.message)
        }
    }

    private fun next(s: Int) {
        if (!running || s != session) return
        taps++
        val interval = prefs.getLong(Cfg.INTERVAL, 50L).coerceAtLeast(1L)
        val first = prefs.getLong(Cfg.FIRST, 0L)
        val delay = if (taps == 1 && first > 0L) first else interval
        val r = Runnable { tapOnce(s) }
        pending = r
        handler.postDelayed(r, delay)
    }

    private fun onTap() {
        if (running) stopTapping() else startTapping()
    }

    // ----- экран выбора точки -----

    private fun beginPick() {
        if (picker != null) return
        stopTapping()
        val v = PickView(this)
        val p = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            baseFlags
        )
        try {
            wm.addView(v, p)
            picker = v
        } catch (e: Exception) {
            toast("Не удалось открыть выбор точки")
        }
    }

    private fun endPick() {
        val v = picker
        if (v != null) {
            try {
                wm.removeView(v)
            } catch (e: Exception) {
            }
            picker = null
        }
    }

    // ----- плавающие элементы -----

    private fun refreshOverlays() {
        if (prefs.getBoolean(Cfg.SHOW_BTN, true)) {
            showButton()
            showMarker()
        } else {
            hideButton()
            hideMarker()
        }
    }

    private fun overlayParams(w: Int, h: Int, flags: Int): WindowManager.LayoutParams {
        val p = WindowManager.LayoutParams(
            w,
            h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.LEFT
        return p
    }

    private fun showButton() {
        val size = dp(52)
        val dm = resources.displayMetrics
        val maxX = maxOf(0, dm.widthPixels - size)
        val maxY = maxOf(0, dm.heightPixels - size)
        val x = prefs.getInt(Cfg.BTN_X, maxX - dp(8)).coerceIn(0, maxX)
        val y = prefs.getInt(Cfg.BTN_Y, dm.heightPixels / 3).coerceIn(0, maxY)
        val existing = button
        val lp0 = buttonLp
        if (existing != null && lp0 != null) {
            if (lp0.x != x || lp0.y != y) {
                lp0.x = x
                lp0.y = y
                try {
                    wm.updateViewLayout(existing, lp0)
                } catch (e: Exception) {
                }
            }
            return
        }
        val v = FloatButton(this)
        val lp = overlayParams(size, size, baseFlags)
        lp.x = x
        lp.y = y
        try {
            wm.addView(v, lp)
            button = v
            buttonLp = lp
            v.active = running
        } catch (e: Exception) {
            toast("Не удалось показать кнопку")
        }
    }

    private fun hideButton() {
        val v = button
        if (v != null) {
            try {
                wm.removeView(v)
            } catch (e: Exception) {
            }
            button = null
            buttonLp = null
        }
    }

    private fun showMarker() {
        val x = prefs.getInt(Cfg.TAP_X, -1)
        val y = prefs.getInt(Cfg.TAP_Y, -1)
        if (x < 0 || y < 0) {
            hideMarker()
            return
        }
        val size = dp(40)
        val m = marker
        val lp0 = markerLp
        if (m != null && lp0 != null) {
            lp0.x = x - size / 2
            lp0.y = y - size / 2
            try {
                wm.updateViewLayout(m, lp0)
            } catch (e: Exception) {
            }
            return
        }
        val v = MarkerView(this)
        val lp = overlayParams(
            size,
            size,
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        )
        lp.x = x - size / 2
        lp.y = y - size / 2
        try {
            wm.addView(v, lp)
            marker = v
            markerLp = lp
        } catch (e: Exception) {
        }
    }

    private fun hideMarker() {
        val v = marker
        if (v != null) {
            try {
                wm.removeView(v)
            } catch (e: Exception) {
            }
            marker = null
            markerLp = null
        }
    }

    private fun cleanup() {
        stopTapping()
        endPick()
        hideButton()
        hideMarker()
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        } catch (e: Exception) {
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // Плавающая кнопка: касание = старт/стоп, долгое нажатие = выбор точки, перетаскивание = переместить
    private inner class FloatButton(ctx: Context) : View(ctx) {
        var active = false
            set(value) {
                field = value
                invalidate()
            }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        private var longDone = false

        private val longRunnable = Runnable {
            if (!moved) {
                longDone = true
                beginPick()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            paint.style = Paint.Style.FILL
            paint.color = if (active) 0xDDE53935.toInt() else 0xDD2E7D32.toInt()
            canvas.drawCircle(w / 2, w / 2, w / 2 - 2f, paint)
            paint.color = Color.WHITE
            if (active) {
                canvas.drawRect(w * 0.34f, w * 0.34f, w * 0.66f, w * 0.66f, paint)
            } else {
                val tri = Path()
                tri.moveTo(w * 0.40f, w * 0.30f)
                tri.lineTo(w * 0.72f, w * 0.50f)
                tri.lineTo(w * 0.40f, w * 0.70f)
                tri.close()
                canvas.drawPath(tri, paint)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val lp = buttonLp ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    longDone = false
                    postDelayed(longRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && Math.abs(dx) + Math.abs(dy) > slop) {
                        moved = true
                        removeCallbacks(longRunnable)
                    }
                    if (moved) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        try {
                            wm.updateViewLayout(this, lp)
                        } catch (x: Exception) {
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longRunnable)
                    if (moved) {
                        prefs.edit().putInt(Cfg.BTN_X, lp.x).putInt(Cfg.BTN_Y, lp.y).apply()
                    } else if (!longDone) {
                        onTap()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longRunnable)
                }
            }
            return true
        }
    }

    // Затемнение на весь экран: одно касание = новая точка тапа
    private inner class PickView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            setBackgroundColor(0x88000000.toInt())
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = Color.WHITE
            paint.textSize = dp(18).toFloat()
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("Коснитесь места, где нужно тапать", width / 2f, height / 2f, paint)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val x = e.rawX.toInt()
                val y = e.rawY.toInt()
                prefs.edit().putInt(Cfg.TAP_X, x).putInt(Cfg.TAP_Y, y).apply()
                endPick()
                toast("Точка сохранена: $x, $y")
            }
            return true
        }
    }

    // Кольцо на сохранённой точке (сквозное, тапы через него проходят)
    private inner class MarkerView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val c = width / 2f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(3).toFloat()
            paint.color = 0xCCFFC107.toInt()
            canvas.drawCircle(c, c, c - dp(4), paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(c, c, dp(3).toFloat(), paint)
        }
    }
}

// ---------- Экран настроек ----------

class NimbusActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var status: TextView
    private lateinit var triggerText: TextView
    private lateinit var pointText: TextView
    private lateinit var captureBtn: Button
    private lateinit var intervalEdit: EditText
    private lateinit var firstEdit: EditText
    private lateinit var crashBox: LinearLayout
    private lateinit var crashText: TextView
    private var uiReady = false
    private var capturing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        try {
            prefs = Cfg.prefs(this)
            setContentView(buildUi())
            uiReady = true
        } catch (t: Throwable) {
            val tv = TextView(this)
            tv.setTextIsSelectable(true)
            tv.text = "Ошибка запуска:\n" + Log.getStackTraceString(t)
            tv.setPadding(dp(16), dp(48), dp(16), dp(16))
            val sv = ScrollView(this)
            sv.addView(tv)
            setContentView(sv)
        }
    }

    override fun onResume() {
        super.onResume()
        if (uiReady) refresh()
    }

    override fun onPause() {
        if (uiReady) stopCapture()
        super.onPause()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(48), dp(16), dp(32))

        root.addView(mkText("Nimbus", 26f))

        status = mkText("", 16f)
        root.addView(status)
        root.addView(mkButton("Открыть специальные возможности") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(mkButton("Сведения о приложении (⋮ - Разрешить ограниченные настройки)") {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + packageName)
                )
            )
        })

        val enabledSwitch = Switch(this)
        enabledSwitch.text = "Триггер включён"
        enabledSwitch.isChecked = prefs.getBoolean(Cfg.ENABLED, true)
        enabledSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Cfg.ENABLED, checked).apply()
        }
        root.addView(enabledSwitch)

        triggerText = mkText("", 16f)
        root.addView(triggerText)
        captureBtn = mkButton("Изменить клавишу триггера") {
            if (capturing) stopCapture() else startCapture()
        }
        root.addView(captureBtn)

        root.addView(mkText("Пауза между тапами, мс", 14f))
        intervalEdit = EditText(this)
        intervalEdit.inputType = InputType.TYPE_CLASS_NUMBER
        intervalEdit.setText(prefs.getLong(Cfg.INTERVAL, 50L).toString())
        root.addView(intervalEdit)

        root.addView(mkText("Пауза до первого повтора, мс", 14f))
        firstEdit = EditText(this)
        firstEdit.inputType = InputType.TYPE_CLASS_NUMBER
        firstEdit.setText(prefs.getLong(Cfg.FIRST, 0L).toString())
        root.addView(firstEdit)

        root.addView(mkButton("Сохранить") { save() })

        val buttonSwitch = Switch(this)
        buttonSwitch.text = "Показывать плавающую кнопку"
        buttonSwitch.isChecked = prefs.getBoolean(Cfg.SHOW_BTN, true)
        buttonSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Cfg.SHOW_BTN, checked).apply()
        }
        root.addView(buttonSwitch)

        pointText = mkText("", 16f)
        root.addView(pointText)

        root.addView(
            mkText(
                "Как пользоваться:\n" +
                        "1. Включите службу (кнопка вверху).\n" +
                        "2. Долго удерживайте плавающую кнопку и коснитесь места, куда нужно тапать.\n" +
                        "3. Удерживайте клавишу триггера: идут тапы, отпустили: стоп.\n" +
                        "4. Короткое касание кнопки: старт/стоп. Кнопку можно перетаскивать.",
                14f
            )
        )

        crashBox = LinearLayout(this)
        crashBox.orientation = LinearLayout.VERTICAL
        crashBox.addView(mkText("Последняя ошибка (скопируйте и пришлите):", 14f))
        crashText = TextView(this)
        crashText.setTextIsSelectable(true)
        crashText.textSize = 11f
        crashBox.addView(crashText)
        crashBox.addView(mkButton("Очистить ошибку") {
            prefs.edit().remove(Cfg.CRASH).apply()
            refresh()
        })
        root.addView(crashBox)

        val scroll = ScrollView(this)
        scroll.addView(root)
        return scroll
    }

    private fun refresh() {
        status.text = if (serviceEnabled()) {
            "Служба: включена"
        } else {
            "Служба ВЫКЛЮЧЕНА. Включите Nimbus в специальных возможностях."
        }
        val code = prefs.getInt(Cfg.TRIGGER, KeyEvent.KEYCODE_VOLUME_DOWN)
        triggerText.text = "Клавиша триггера: " +
                KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
        val x = prefs.getInt(Cfg.TAP_X, -1)
        val y = prefs.getInt(Cfg.TAP_Y, -1)
        pointText.text = if (x >= 0 && y >= 0) {
            "Точка тапа: $x, $y"
        } else {
            "Точка тапа не задана: долго удерживайте плавающую кнопку и коснитесь экрана"
        }
        val crash = prefs.getString(Cfg.CRASH, "") ?: ""
        crashBox.visibility = if (crash.isEmpty()) View.GONE else View.VISIBLE
        crashText.text = crash
    }

    private fun save() {
        val interval = intervalEdit.text.toString().trim().toLongOrNull() ?: 50L
        val first = firstEdit.text.toString().trim().toLongOrNull() ?: 0L
        prefs.edit()
            .putLong(Cfg.INTERVAL, interval.coerceIn(1L, 60000L))
            .putLong(Cfg.FIRST, first.coerceIn(0L, 60000L))
            .apply()
        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
    }

    private fun startCapture() {
        capturing = true
        Shared.capturing = true
        captureBtn.text = "Нажмите нужную клавишу (Назад: отмена)"
    }

    private fun stopCapture() {
        capturing = false
        Shared.capturing = false
        captureBtn.text = "Изменить клавишу триггера"
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (capturing) {
            if (keyCode != KeyEvent.KEYCODE_BACK) {
                prefs.edit().putInt(Cfg.TRIGGER, keyCode).apply()
                refresh()
            }
            stopCapture()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun serviceEnabled(): Boolean {
        val list = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val cn = ComponentName(this, NimbusService::class.java)
        val flat = cn.flattenToString()
        val shortName = cn.flattenToShortString()
        return list.split(':').any { it.equals(flat, true) || it.equals(shortName, true) }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun mkText(s: String, size: Float): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setPadding(0, dp(8), 0, dp(4))
        return t
    }

    private fun mkButton(s: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = s
        b.setOnClickListener { onClick() }
        return b
    }
}
