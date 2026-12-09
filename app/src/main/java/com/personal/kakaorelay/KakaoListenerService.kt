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
    private val describedRooms = HashSet<String>()
    private var labelErrorLogged = false

    override fun onListenerConnected() {
        Relay.service = this
        Relay.log("알림 접근 연결됨")
        // 이미 떠 있는 카톡 알림에서 답장 기능만 챙긴다 (이미 받은 메시지는 다시 보내지 않음).
        try {
            activeNotifications?.filter { it.packageName == KAKAO }?.forEach { handle(it, relay = false) }
        } catch (e: Throwable) {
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
        } catch (e: Throwable) {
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

    private fun shortcutLabel(sbn: StatusBarNotification): String? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        return try {
            val ranking = NotificationListenerService.Ranking()
            if (!currentRanking.getRanking(sbn.key, ranking)) return null
            val info = ranking.conversationShortcutInfo ?: return null
            (info.longLabel ?: info.shortLabel)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: Throwable) {
            if (!labelErrorLogged) {
                labelErrorLogged = true
                Relay.log("바로가기 이름 읽기 실패: ${e.javaClass.simpleName} ${e.message}")
            }
            null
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

        val messages = style?.messages.orEmpty()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
        val convTitle = style?.conversationTitle?.toString()?.trim()
        // 1:1로 표시되는 대화는 안드로이드가 방 이름을 이 숨은 칸에 넣는다.
        val hiddenTitle = extras.getCharSequence("android.hiddenConversationTitle")?.toString()?.trim()
        val infoText = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()?.trim()
        // Android 11+: 알림에 연결된 대화 바로가기의 이름 = 카톡 채팅방 이름
        val shortcutLabel = shortcutLabel(sbn)
        val senders = messages.mapNotNull { it.person?.name?.toString() }.toSet()
        val isGroup = style?.isGroupConversation == true || !subText.isNullOrEmpty() || senders.size > 1

        // 방 구분: 카톡이 방마다 붙이는 고유 번호(바로가기 ID, 알림 태그)를 쓴다. 보낸 사람 이름으로 방이 갈라지지 않게.
        val stableId = n.shortcutId?.takeIf { it.isNotEmpty() } ?: sbn.tag?.takeIf { it.isNotEmpty() }
        val explicitName = listOf(shortcutLabel, convTitle, subText, hiddenTitle).firstOrNull { !it.isNullOrEmpty() }
        // 단톡방인데 카톡이 방 이름을 안 알려 주면, 보낸 사람 이름 대신 "이름 없는 단톡방"으로 둔다 (웹에서 이름을 정할 수 있음).
        val fallbackName = explicitName ?: if (isGroup && stableId != null) "이름 없는 단톡방" else title
        if (fallbackName == null) {
            if (relay) Relay.log("카톡 알림: 방 이름이 없어 건너뜀 (채널 ${n.channelId})")
            return
        }
        // 단톡방인데 방 이름을 못 찾았으면 보낸 사람 이름을 방 이름으로 쓰지 않는다.
        val roomName: String? = explicitName ?: if (isGroup) null else title
        val shownName = roomName ?: fallbackName
        val key = Relay.roomKey(if (stableId != null) "kakao:$stableId" else fallbackName)

        if (relay && describedRooms.add(key)) {
            Relay.log(
                "알림 구조 [$shownName] id=${sbn.id} tag=${sbn.tag} shortcut=${n.shortcutId} group=${n.group} " +
                    "channel=${n.channelId} title=$title label=$shortcutLabel sub=$subText conv=$convTitle hidden=$hiddenTitle info=$infoText " +
                    "styleGroup=${style?.isGroupConversation} senders=${senders.size} extras=${extras.keySet().sorted()}"
            )
        }

        val action = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val newlyReplyable = action != null && !replyActions.containsKey(key)
        if (action != null) replyActions[key] = action

        val last = lastTime(key)
        var newest = last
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
                val sender = person.name?.toString() ?: title ?: shownName
                if (relay) Relay.incoming(key, roomName, fallbackName, sender, text, t, action != null, isGroup)
                relayed++
            }
        } else {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val t = n.`when`
            if (text != null && t > last) {
                newest = t
                if (relay) Relay.incoming(key, roomName, fallbackName, title ?: shownName, text, t, action != null, isGroup)
                relayed++
            } else {
                old++
            }
        }
        if (relay) {
            Relay.log(
                "카톡 알림 [$shownName] 전달 ${relayed}개, 이미 보낸 것 ${old}개, 내 메시지 ${mine}개" +
                    (if (messages.isEmpty()) ", 기본 형식" else "") +
                    (if (action == null) ", 답장 기능 없음" else "")
            )
        }
        if (newest > last) setLastTime(key, newest)
        if (newlyReplyable) Relay.setCanReply(key, roomName, fallbackName, true)
    }
}
