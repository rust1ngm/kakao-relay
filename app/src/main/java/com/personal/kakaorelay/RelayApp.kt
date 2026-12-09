package com.personal.kakaorelay

import android.app.Application
import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter

class RelayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Relay.init(this)
        // 앱이 꺼질 만한 오류가 나면 내용을 저장해 두고, 다음 실행 때 화면과 웹 기록에 보여 준다.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                getSharedPreferences("relay", Context.MODE_PRIVATE).edit()
                    .putString("lastCrash", "앱 ${BuildConfig.VERSION_NAME}\n" + sw.toString().take(3000))
                    .commit()
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
