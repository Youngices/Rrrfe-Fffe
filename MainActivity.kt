package com.example.clicker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.*

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showPinScreen()
    }

    private fun showPinScreen() {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER
        }

        TextView(this).apply {
            text = "Введите код"
            textSize = 20f
            gravity = Gravity.CENTER
        }.also { root.addView(it) }

        val pinField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            gravity = Gravity.CENTER
            filters = arrayOf(InputFilter.LengthFilter(4))
        }.also { root.addView(it) }

        Button(this).apply {
            text = "Войти"
            setOnClickListener {
                if (pinField.text.toString() == PIN_CODE) {
                    setContentView(buildSettingsView())
                } else {
                    Toast.makeText(this@MainActivity, "Неверный код", Toast.LENGTH_SHORT).show()
                    pinField.text.clear()
                }
            }
        }.also { root.addView(it) }

        setContentView(centered(root))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun buildSettingsView(): View {
        val cfg = ConfigStore.load(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun label(value: String) = TextView(this).also { it.text = value; root.addView(it) }
        fun header(value: String) {
            label("\n$value").textSize = 18f
        }
        fun box(title: String, value: Boolean) = CheckBox(this).apply {
            text = title
            isChecked = value
        }.also { root.addView(it) }
        fun choice(selected: Int, vararg names: String): () -> Int {
            val group = RadioGroup(this)
            names.forEachIndexed { index, name ->
                val item = RadioButton(this)
                item.id = index + 1
                item.text = name
                group.addView(item)
            }
            group.check(selected + 1)
            root.addView(group)
            return { group.checkedRadioButtonId - 1 }
        }
        fun slider(title: String, min: Int, max: Int, value: Int, note: (Int) -> String = { "" }): () -> Int {
            val caption = label("")
            val bar = SeekBar(this)
            bar.max = max - min
            bar.progress = (value - min).coerceIn(0, max - min)
            fun refresh() {
                val current = bar.progress + min
                caption.text = "$title: $current${note(current)}"
            }
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = refresh()
                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
            refresh()
            root.addView(bar)
            return { bar.progress + min }
        }
        fun button(title: String, onClick: Button.() -> Unit) = Button(this).apply {
            text = title
            setOnClickListener { onClick() }
        }.also { root.addView(it) }

        header("Триггер")
        val enabled = box("Кеймап включён (клавиша работает)", cfg.enabled)
        var keyCode = cfg.keyCode
        fun keyName() = "Клавиша: " + KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
        val keyLabel = label(keyName())
        button("Записать триггер") {
            val service = ClickerService.instance
            if (service == null) {
                toast("Сначала включите службу доступности")
            } else {
                text = "Нажмите клавишу (5 с)"
                service.recordTrigger { code ->
                    text = "Записать триггер"
                    if (code != null) {
                        keyCode = code
                        keyLabel.text = keyName()
                    }
                }
            }
        }
        val pressType = choice(cfg.pressType, "Короткое нажатие", "Долгое нажатие", "Двойное нажатие")
        val longPress = slider("Задержка долгого нажатия, мс", 100, 2000, cfg.longPressMs)
        val doublePress = slider("Окно двойного нажатия, мс", 100, 1000, cfg.doublePressMs)
        val doNotRemap = box("Не переназначать (клавиша делает и обычное действие)", cfg.doNotRemap)

        header("Действие: тап по экрану")
        label("Точка: долгое нажатие на плавающую кнопку, затем касание нужного места.")
        val repeatBox = box("Повторять", cfg.repeat)
        val repeatEvery = slider("Повторять каждые, мс", 20, 1000, cfg.repeatEveryMs) { " (до ${1000 / it} в секунду)" }
        val repeatDelay = slider("Пауза до первого повтора, мс", 0, 2000, cfg.repeatDelayMs)
        val limit = slider("Лимит повторов (0 = без лимита)", 0, 200, cfg.repeatLimit)
        label("Остановить, когда:")
        val stopMode = choice(cfg.stopMode, "Триггер отпущен", "Триггер нажат ещё раз", "Достигнут лимит")
        val holdDown = box("Удерживать касание (Hold down)", cfg.holdDown)
        val holdMs = slider("Длительность удержания при повторе, мс", 1, 2000, cfg.holdMs)
        val times = slider("Сколько раз за срабатывание", 1, 20, cfg.times)

        header("Опции")
        val vibrate = box("Вибрация", cfg.vibrate)
        val vibrateMs = slider("Длительность вибрации, мс", 10, 1000, cfg.vibrateMs)
        val showToast = box("Сообщение на экране", cfg.toast)

        fun save() {
            ClickerService.instance?.engine?.stop()
            ConfigStore.save(
                this,
                // точка читается заново: её могли выбрать через плавающую кнопку
                ConfigStore.load(this).copy(
                    enabled = enabled.isChecked,
                    keyCode = keyCode,
                    pressType = pressType(),
                    doNotRemap = doNotRemap.isChecked,
                    longPressMs = longPress(),
                    doublePressMs = doublePress(),
                    repeat = repeatBox.isChecked,
                    repeatEveryMs = repeatEvery(),
                    repeatDelayMs = repeatDelay(),
                    repeatLimit = limit(),
                    stopMode = stopMode(),
                    holdDown = holdDown.isChecked,
                    holdMs = holdMs(),
                    times = times(),
                    vibrate = vibrate.isChecked,
                    vibrateMs = vibrateMs(),
                    toast = showToast.isChecked,
                ),
            )
        }

        header("")
        button("Сохранить") {
            save()
            toast("Сохранено")
        }
        button("Включить службу доступности") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button("Показать/скрыть плавающую кнопку") {
            save()
            val service = ClickerService.instance
            if (service == null) toast("Сначала включите службу доступности") else service.zone.toggle()
        }

        return centered(root)
    }

    // На планшете форма не растягивается и помещается в обеих ориентациях.
    private fun centered(content: View): View {
        val dm = resources.displayMetrics
        val maxW = minOf(dm.widthPixels, dm.heightPixels, (600 * dm.density).toInt())
        return ScrollView(this).apply {
            isFillViewport = true
            addView(content, FrameLayout.LayoutParams(maxW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
    }

    private companion object {
        const val PIN_CODE = "0000"
    }
}
