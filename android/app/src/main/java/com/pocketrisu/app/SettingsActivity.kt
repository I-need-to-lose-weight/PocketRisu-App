package com.pocketrisu.app

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** 설정: server address, strong keep-alive, and the system switches the live notification needs. */
class SettingsActivity : ComponentActivity() {
    private lateinit var server: EditText
    private lateinit var strong: Switch
    private lateinit var notifyStatus: TextView
    private lateinit var promoteStatus: TextView
    private lateinit var batteryStatus: TextView
    private lateinit var updateStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }

        column.addView(heading("서버"))
        server = EditText(this).apply {
            setText(AppSettings.rawServer(context))
            hint = "https://risu.example.com"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        column.addView(server)
        column.addView(note("본인의 PocketRisu 서버 주소를 입력하세요. (예: https://risu.example.com 또는 http://192.168.0.10:6001)"))

        column.addView(heading("백그라운드"))
        strong = Switch(this).apply {
            text = "강력 유지 모드"
            textSize = 16f
            isChecked = AppSettings.prefs(context).getBoolean(AppSettings.KEY_STRONG, true)
        }
        column.addView(strong)
        column.addView(
            note(
                "켜 두면 응답을 생성하는 동안 페이지 안에서도 들리지 않는 소리를 재생해서, " +
                    "다른 앱으로 넘어가도 페이지의 타이머가 느려지지 않게 합니다."
            )
        )

        column.addView(heading("알림과 Now Bar"))
        notifyStatus = status()
        column.addView(notifyStatus)
        column.addView(button("알림 설정 열기") {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        })
        promoteStatus = status()
        column.addView(promoteStatus)
        if (Build.VERSION.SDK_INT >= 36) {
            column.addView(button("실시간 알림(Live Update) 설정 열기") {
                openOr(
                    Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                )
            })
        }
        column.addView(
            note(
                "응답을 생성하는 동안 Android 16의 실시간 알림(Live Update)을 띄웁니다. " +
                    "One UI 8 이상에서는 Now Bar와 잠금 화면, 상태 표시줄 칩에 나타납니다.\n" +
                    "Now Bar에 나타나지 않으면 설정 › 개발자 옵션에서 '모든 앱에 실시간 알림 표시'" +
                    "(Live notifications for all apps)를 켜세요. One UI는 허용된 앱만 Now Bar에 올리기 때문입니다."
            )
        )

        column.addView(heading("배터리"))
        batteryStatus = status()
        column.addView(batteryStatus)
        column.addView(button("배터리 최적화에서 제외") { askBatteryExemption() })
        column.addView(
            note(
                "응답을 생성하는 동안에는 포그라운드 서비스로 앱을 깨워 둡니다. " +
                    "그래도 백그라운드에서 끊기면 배터리 최적화에서 제외하고, " +
                    "Samsung이라면 설정 › 배터리 › 백그라운드 사용 제한에서 PocketRisu를 '사용 안 함 앱'에서 빼 주세요."
            )
        )

        column.addView(heading("업데이트"))
        updateStatus = status().apply { text = "현재 버전: v${BuildConfig.VERSION_NAME}" }
        column.addView(updateStatus)
        column.addView(button("업데이트 확인") {
            UpdateChecker.checkManually(this) { msg -> updateStatus.text = msg }
        })
        column.addView(note("GitHub Releases에서 새 버전이 올라오면 앱 안에서 바로 APK를 받아 설치할 수 있습니다."))

        column.addView(Button(this).apply {
            text = "저장"
            setOnClickListener { save() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(24)
        })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF121212.toInt())
            addView(column)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        UpdateChecker.resumePendingInstallIfPermitted(this)
        val notifications = NotificationManagerCompat.from(this).areNotificationsEnabled()
        notifyStatus.text = if (notifications) "알림: 켜짐" else "알림: 꺼짐 — 진행 상황과 완료 알림이 보이지 않습니다."

        promoteStatus.text = if (Build.VERSION.SDK_INT >= 36) {
            val nm = getSystemService(NotificationManager::class.java)
            val allowed = nm.canPostPromotedNotifications()
            val promotable = GenerationTracker.hasPromotableCharacteristics()
            when {
                allowed && promotable == true -> "실시간 알림: 허용됨 (Live Update 규격 통과)"
                allowed && promotable == false -> "실시간 알림: 허용됨 (알림 규격 미충족 — 채널/스타일 확인 필요)"
                allowed -> "실시간 알림: 허용됨"
                else -> "실시간 알림: 꺼짐 — 아래에서 켜 주세요."
            }
        } else {
            "실시간 알림: Android 16부터 지원합니다. 이 기기에서는 일반 진행 알림으로 보입니다."
        }

        val pm = getSystemService(PowerManager::class.java)
        batteryStatus.text = if (pm.isIgnoringBatteryOptimizations(packageName)) "배터리 최적화: 제외됨" else "배터리 최적화: 적용 중"
    }

    private fun save() {
        val raw = server.text.toString().trim()
        if (AppSettings.parseServer(raw) == null) {
            Toast.makeText(this, "주소가 올바르지 않습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        AppSettings.prefs(this).edit()
            .putString(AppSettings.KEY_SERVER, raw)
            .putBoolean(AppSettings.KEY_STRONG, strong.isChecked)
            .apply()
        Toast.makeText(this, "저장했어요.", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    @SuppressLint("BatteryLife") // sideloaded; the user asks for it here
    private fun askBatteryExemption() {
        openOr(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }

    private fun openOr(first: Intent, fallback: Intent) {
        try {
            startActivity(first)
        } catch (e: Exception) {
            try { startActivity(fallback) } catch (_: Exception) {}
        }
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(0xFF8B7CF6.toInt())
        setPadding(0, dp(24), 0, dp(8))
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.GRAY)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun status() = TextView(this).apply {
        textSize = 15f
        setTextColor(Color.WHITE)
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener(View.OnClickListener { onClick() })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
