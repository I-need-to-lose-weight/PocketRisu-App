package com.pocketrisu.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.CancellationSignal
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.TranslateAnimation
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen dark native 4-digit PIN pad overlay supporting:
 *  - UNLOCK: verify existing PIN (+ optional BiometricPrompt trigger)
 *  - SETUP: enter a new 4-digit PIN twice and confirm
 */
class PinLockView(
    private val activity: Activity,
    private val mode: Mode,
    private val titleText: String,
    private val subtitleText: String,
    private val allowBiometric: Boolean = false,
    private val allowCancel: Boolean = false,
    private val onUnlocked: () -> Unit = {},
    private val onPinCreated: (String) -> Unit = {},
    private val onCancel: () -> Unit = {},
) : FrameLayout(activity) {

    enum class Mode { UNLOCK, SETUP }

    private val entered = StringBuilder()
    private var firstPin: String? = null
    private val dots = ArrayList<View>(4)
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var errorView: TextView
    private lateinit var dotsRow: LinearLayout
    private var biometricCancel: CancellationSignal? = null

    init {
        setBackgroundColor(0xFF0E1117.toInt())
        isClickable = true
        isFocusable = true

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(48), dp(24), dp(36))
        }

        if (allowCancel) {
            val topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            val cancelBtn = TextView(activity).apply {
                text = "취소"
                setTextColor(0xFF9CA3AF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener {
                    cancelBiometric()
                    onCancel()
                }
            }
            topBar.addView(cancelBtn)
            root.addView(topBar, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        val spacerTop = View(activity)
        root.addView(spacerTop, LinearLayout.LayoutParams(MATCH, 0, 1f))

        titleView = TextView(activity).apply {
            text = titleText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(titleView)

        subtitleView = TextView(activity).apply {
            text = subtitleText
            setTextColor(0xFF9CA3AF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(28))
        }
        root.addView(subtitleView)

        dotsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        repeat(4) {
            val dot = View(activity).apply {
                background = dotDrawable(filled = false)
            }
            dots.add(dot)
            val lp = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                setMargins(dp(10), 0, dp(10), 0)
            }
            dotsRow.addView(dot, lp)
        }
        root.addView(dotsRow)

        errorView = TextView(activity).apply {
            text = ""
            setTextColor(0xFFF87171.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(24))
            minHeight = dp(44)
        }
        root.addView(errorView)

        // 3x4 keypad
        val keypad = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(if (allowBiometric && mode == Mode.UNLOCK) "BIO" else "", "0", "DEL"),
        )
        for (row in rows) {
            val rowLayout = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (key in row) {
                val cell = createKey(key)
                val lp = LinearLayout.LayoutParams(dp(76), dp(64)).apply {
                    setMargins(dp(10), dp(6), dp(10), dp(6))
                }
                rowLayout.addView(cell, lp)
            }
            keypad.addView(rowLayout)
        }
        root.addView(keypad)

        val spacerBottom = View(activity)
        root.addView(spacerBottom, LinearLayout.LayoutParams(MATCH, 0, 1f))

        addView(root, LayoutParams(MATCH, MATCH))
    }

    fun triggerBiometricIfAllowed() {
        if (mode != Mode.UNLOCK || !allowBiometric) return
        cancelBiometric()
        biometricCancel = AppLock.promptBiometric(
            activity = activity,
            onSuccess = {
                biometricCancel = null
                onUnlocked()
            },
            onFallbackToPin = {
                biometricCancel = null
            },
        )
    }

    fun cancelBiometric() {
        try { biometricCancel?.cancel() } catch (_: Exception) {}
        biometricCancel = null
    }

    private fun createKey(key: String): View {
        if (key.isEmpty()) return View(activity)
        return TextView(activity).apply {
            gravity = Gravity.CENTER
            text = when (key) {
                "DEL" -> "⌫"
                "BIO" -> "지문"
                else -> key
            }
            setTextColor(if (key == "BIO") 0xFF34D399.toInt() else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (key == "BIO") 15f else 24f)
            typeface = if (key == "BIO") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            background = keyDrawable(key == "BIO" || key == "DEL")
            isClickable = true
            isFocusable = true
            setOnClickListener {
                when (key) {
                    "DEL" -> onBackspace()
                    "BIO" -> triggerBiometricIfAllowed()
                    else -> onDigit(key[0])
                }
            }
        }
    }

    private fun onDigit(c: Char) {
        if (entered.length >= 4) return
        if (mode == Mode.UNLOCK) {
            val wait = AppLock.remainingCooldownSeconds(activity)
            if (wait > 0) {
                errorView.text = "잠시 후 다시 시도해 주세요 (${wait}초)"
                shakeDots()
                return
            }
        }
        errorView.text = ""
        entered.append(c)
        refreshDots()
        if (entered.length == 4) {
            val pin = entered.toString()
            postDelayed({ handleCompletePin(pin) }, 80)
        }
    }

    private fun onBackspace() {
        if (entered.isNotEmpty()) {
            entered.deleteCharAt(entered.length - 1)
            refreshDots()
        }
    }

    private fun handleCompletePin(pin: String) {
        when (mode) {
            Mode.UNLOCK -> {
                if (AppLock.verifyPin(activity, pin)) {
                    cancelBiometric()
                    onUnlocked()
                } else {
                    entered.clear()
                    refreshDots()
                    val wait = AppLock.remainingCooldownSeconds(activity)
                    errorView.text = if (wait > 0) {
                        "PIN을 여러 번 틀렸습니다. ${wait}초 후 다시 시도하세요."
                    } else {
                        "PIN 번호가 일치하지 않습니다."
                    }
                    shakeDots()
                }
            }
            Mode.SETUP -> {
                val first = firstPin
                if (first == null) {
                    firstPin = pin
                    entered.clear()
                    refreshDots()
                    titleView.text = "PIN 한 번 더 입력"
                    subtitleView.text = "확인을 위해 같은 4자리 번호를 다시 입력하세요."
                } else if (first == pin) {
                    onPinCreated(pin)
                } else {
                    firstPin = null
                    entered.clear()
                    refreshDots()
                    titleView.text = titleText
                    subtitleView.text = subtitleText
                    errorView.text = "PIN이 서로 다릅니다. 처음부터 다시 입력하세요."
                    shakeDots()
                }
            }
        }
    }

    private fun refreshDots() {
        for (i in dots.indices) {
            dots[i].background = dotDrawable(filled = i < entered.length)
        }
    }

    private fun shakeDots() {
        val anim = TranslateAnimation(-16f, 16f, 0f, 0f).apply {
            duration = 55
            repeatCount = 4
            repeatMode = TranslateAnimation.REVERSE
        }
        dotsRow.startAnimation(anim)
    }

    private fun dotDrawable(filled: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        if (filled) {
            setColor(0xFF34D399.toInt())
        } else {
            setColor(Color.TRANSPARENT)
            setStroke(dp(2), 0xFF4B5563.toInt())
        }
    }

    private fun keyDrawable(subtle: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18).toFloat()
        setColor(if (subtle) 0xFF161B26.toInt() else 0xFF1F2633.toInt())
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = LayoutParams.MATCH_PARENT
        const val WRAP = LayoutParams.WRAP_CONTENT
    }
}
