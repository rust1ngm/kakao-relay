package com.personal.kakaorelay

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/** 카카오톡 알림을 읽어 중계하고, 알림의 '답장' 기능으로 메시지를 보낸다. */
class KakaoListenerService : NotificationListenerService() {

    companion object {
        const val KAKAO = "com.kakao.talk"
    }

    private val replyActions = HashMap<String, Notification.Action>()

    override fun onListenerConnected() {
        Relay.service = this
        Relay.log("알림 접근 연결됨")
        // 이미 떠 있는 카톡 알림에서 답장 기능만 챙긴다 (이미 받은 메시지는 다시 보내지 않음).
        try {
            activeNotifications?.filter { it.packageName == KAKAO }?.forEach { handle(it, relay = false) }
        } catch (e: Exception) {
            Relay.log("기존 알림 읽기 오류: ${e.message}")
        }
        Relay.start()
    }

    override fun onListenerDisconnected() {
        if (Relay.service === this) Relay.service = null
        Relay.log("알림 접근 끊김, 다시 연결 요청")
        requestRebind(ComponentName(this, KakaoListenerService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != KAKAO) return
        Relay.lastKakaoAt = System.currentTimeMillis()
        try {
            handle(sbn, relay = true)
        } catch (e: Exception) {
            Relay.log("알림 처리 오류: ${e.message}")
        }
    }

    fun canReply(roomKey: String) = replyActions.containsKey(roomKey)

    /** 성공하면 null, 실패하면 이유를 돌려준다. */
    fun sendReply(roomKey: String, text: String): String? {
        val action = replyActions[roomKey]
            ?: return "이 방은 태블릿에 새 메시지 알림이 한 번 와야 답장할 수 있습니다"
        val inputs = action.remoteInputs ?: return "이 알림에는 답장 기능이 없습니다"
        val intent = Intent()
        val results = Bundle()
        for (input in inputs) results.putCharSequence(input.resultKey, text)
        RemoteInput.addResultsToIntent(inputs, intent, results)
        return try {
            action.actionIntent.send(this, 0, intent)
            null
        } catch (e: PendingIntent.CanceledException) {
            replyActions.remove(roomKey)
            "답장 연결이 만료되었습니다. 이 방에 새 메시지가 오면 다시 보내세요"
        }
    }

    private fun lastTime(key: String) = Relay.prefs().getLong("last_$key", 0L)
    private fun setLastTime(key: String, t: Long) = Relay.prefs().edit().putLong("last_$key", t).apply()

    private fun handle(sbn: StatusBarNotification, relay: Boolean) {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
            if (relay) Relay.log("카톡 알림: 묶음 요약 알림이라 건너뜀")
            return
        }
        val extras = n.extras
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
        val convTitle = style?.conversationTitle?.toString()?.trim()
        val isGroup = style?.isGroupConversation == true || !subText.isNullOrEmpty()
        val roomName = listOf(convTitle, subText, title).firstOrNull { !it.isNullOrEmpty() }
        if (roomName == null) {
            if (relay) Relay.log("카톡 알림: 방 이름이 없어 건너뜀 (채널 ${n.channelId})")
            return
        }
        val key = Relay.roomKey(roomName)

        val action = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val newlyReplyable = action != null && !replyActions.containsKey(key)
        if (action != null) replyActions[key] = action

        val last = lastTime(key)
        var newest = last
        val messages = style?.messages.orEmpty()
        val userKey = style?.user?.key
        var relayed = 0
        var old = 0
        var mine = 0
        if (messages.isNotEmpty()) {
            for (m in messages) {
                val t = m.timestamp
                if (t <= last) { old++; continue }
                if (t > newest) newest = t
                val person = m.person
                if (person == null || (userKey != null && person.key == userKey)) { mine++; continue } // 내가 보낸 메시지
                val text = m.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: if (m.dataMimeType?.startsWith("image/") == true) "(사진)" else "(내용 없음)"
                val sender = person.name?.toString() ?: title ?: roomName
                if (relay) Relay.incoming(key, roomName, sender, text, t, action != null, isGroup)
                relayed++
            }
        } else {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val t = n.`when`
            if (text != null && t > last) {
                newest = t
                if (relay) Relay.incoming(key, roomName, title ?: roomName, text, t, action != null, isGroup)
                relayed++
            } else {
                old++
            }
        }
        if (relay) {
            Relay.log(
                "카톡 알림 [$roomName] 전달 ${relayed}개, 이미 보낸 것 ${old}개, 내 메시지 ${mine}개" +
                    (if (messages.isEmpty()) ", 기본 형식" else "") +
                    (if (action == null) ", 답장 기능 없음" else "")
            )
        }
        if (newest > last) setLastTime(key, newest)
        if (newlyReplyable) Relay.setCanReply(key, roomName, true)
    }
}
