package com.personal.kakaorelay

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun text(size: Float) = TextView(this).apply { textSize = size; setPadding(0, pad / 2, 0, pad / 2) }
        fun button(label: String, onClick: () -> Unit) =
            Button(this).apply { text = label; setOnClickListener { onClick() } }.also { column.addView(it) }

        column.addView(text(22f).apply { text = "카톡 중계 ${BuildConfig.VERSION_NAME}" })
        status = text(16f).also { column.addView(it) }
        Relay.prefs().getString("lastCrash", null)?.let { crash ->
            column.addView(text(12f).apply {
                setTextColor(0xFFC62828.toInt())
                text = "지난번 앱 꺼짐 오류 (서버에 연결되면 웹 기록으로 올라갑니다)\n$crash"
            })
        }

        val email = EditText(this).apply {
            hint = "Firebase 로그인 이메일"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(Relay.prefs().getString("email", ""))
        }
        val password = EditText(this).apply {
            hint = "Firebase 로그인 비밀번호"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(Relay.prefs().getString("password", ""))
        }
        column.addView(email)
        column.addView(password)
        button("저장하고 로그인") {
            Relay.prefs().edit()
                .putString("email", email.text.toString().trim())
                .putString("password", password.text.toString())
                .apply()
            Relay.restart()
        }
        button("알림 접근 허용 화면 열기") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        button("배터리 최적화에서 제외") {
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            }
            refresh()
        }
        button("웹페이지로 테스트 메시지 보내기") { Relay.sendTest() }

        column.addView(text(14f).apply { text = "기록" })
        logView = text(13f).also { column.addView(it) }

        setContentView(ScrollView(this).apply { addView(column) })
    }

    override fun onResume() {
        super.onResume()
        Relay.onChange = { refresh() }
        if (listenerAllowed() && Relay.service == null) {
            NotificationListenerService.requestRebind(ComponentName(this, KakaoListenerService::class.java))
        }
        Relay.start()
        refresh()
    }

    override fun onPause() {
        super.onPause()
        Relay.onChange = null
    }

    private fun listenerAllowed() = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun refresh() {
        val pm = getSystemService(PowerManager::class.java)
        fun mark(ok: Boolean) = if (ok) "✅" else "❌"
        status.text = listOf(
            "Firebase 설정: ${mark(Relay.configured())}",
            "알림 접근 허용: ${mark(listenerAllowed())}",
            "중계 서비스 실행: ${mark(Relay.service != null)}",
            "배터리 최적화 제외: ${mark(pm.isIgnoringBatteryOptimizations(packageName))}",
            "서버: ${Relay.statusText}",
        ).joinToString("\n")
        logView.text = Relay.logs.joinToString("\n")
        logView.visibility = if (Relay.logs.isEmpty()) View.GONE else View.VISIBLE
    }
}
