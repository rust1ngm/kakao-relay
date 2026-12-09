package com.personal.kakaorelay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Firebase Realtime Database 와 카카오톡 알림 서비스 사이의 중계.
 *
 * kakao/rooms/{roomKey}        방 목록 (이름, 마지막 메시지, 안 읽은 수, 답장 가능 여부)
 * kakao/messages/{roomKey}/..  메시지 (dir: in=받은 것, out=보낸 것)
 * kakao/outbox/..              웹페이지가 넣는 보낼 메시지 → 태블릿이 보내고 지운다
 * kakao/device                 태블릿 상태 (online, lastSeen)
 */
object Relay {
    private const val TAG = "KakaoRelay"
    private const val OUTBOX_MAX_AGE_MS = 10 * 60 * 1000L

    private lateinit var appContext: Context
    private val handler = Handler(Looper.getMainLooper())
    private var fbApp: FirebaseApp? = null
    private var root: DatabaseReference? = null
    private var started = false
    private var outboxListener: ChildEventListener? = null
    private var connectedListener: ValueEventListener? = null
    private val pending = mutableListOf<(DatabaseReference) -> Unit>()

    @Volatile var service: KakaoListenerService? = null
    /** 마지막으로 카카오톡 알림을 본 시각 (웹에서 진단용으로 보여 준다) */
    @Volatile var lastKakaoAt = 0L
    var statusText = "시작 전"
        private set
    val logs = ArrayDeque<String>()
    var onChange: (() -> Unit)? = null

    private val heartbeat = object : Runnable {
        override fun run() {
            root?.child("device")?.updateChildren(
                mapOf(
                    "online" to true, "lastSeen" to ServerValue.TIMESTAMP,
                    "listener" to (service != null), "lastKakao" to lastKakaoAt,
                )
            )
            handler.postDelayed(this, 60_000)
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun configured() = BuildConfig.FB_API_KEY.isNotEmpty() && BuildConfig.FB_DB_URL.isNotEmpty()

    fun prefs() = appContext.getSharedPreferences("relay", Context.MODE_PRIVATE)

    fun roomKey(name: String): String =
        Base64.encodeToString(name.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    fun log(msg: String) {
        Log.i(TAG, msg)
        val line = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date()) + "  " + msg
        val now = System.currentTimeMillis()
        handler.post {
            logs.addFirst(line)
            while (logs.size > 60) logs.removeLast()
            onChange?.invoke()
            // 웹페이지의 '태블릿 기록'에서 볼 수 있게 서버에도 남긴다.
            root?.child("logs")?.push()?.setValue(mapOf("time" to now, "msg" to msg))
        }
    }

    private fun setStatus(s: String) {
        statusText = s
        log(s)
    }

    private fun firebase(): FirebaseApp? {
        fbApp?.let { return it }
        if (!configured()) {
            setStatus("Firebase 설정이 비어 있습니다 (config/firebase-config.json)")
            return null
        }
        val options = FirebaseOptions.Builder()
            .setApiKey(BuildConfig.FB_API_KEY)
            .setApplicationId(BuildConfig.FB_APP_ID)
            .setProjectId(BuildConfig.FB_PROJECT_ID)
            .setDatabaseUrl(BuildConfig.FB_DB_URL)
            .build()
        val app = FirebaseApp.initializeApp(appContext, options, "relay")
        FirebaseDatabase.getInstance(app).setPersistenceEnabled(true)
        fbApp = app
        return app
    }

    /** 저장된 이메일/비밀번호로 로그인하고 중계를 시작한다. 여러 번 불러도 안전하다. */
    fun start() {
        handler.post { startOnMain() }
    }

    private fun startOnMain() {
        if (started) return
        val app = firebase() ?: return
        val email = prefs().getString("email", "").orEmpty()
        val password = prefs().getString("password", "").orEmpty()
        val auth = FirebaseAuth.getInstance(app)
        if (auth.currentUser != null) {
            onSignedIn(app)
            return
        }
        if (email.isEmpty() || password.isEmpty()) {
            setStatus("로그인 정보를 입력하세요")
            return
        }
        setStatus("로그인 중…")
        auth.signInWithEmailAndPassword(email, password)
            .addOnSuccessListener { onSignedIn(app) }
            .addOnFailureListener { setStatus("로그인 실패: ${it.message}") }
    }

    /** 로그인 정보를 바꾼 뒤 다시 로그인한다. */
    fun restart() {
        handler.post {
            stop()
            fbApp?.let { FirebaseAuth.getInstance(it).signOut() }
            startOnMain()
        }
    }

    private fun stop() {
        val r = root
        if (r != null) {
            outboxListener?.let { r.child("outbox").removeEventListener(it) }
            connectedListener?.let { r.database.getReference(".info/connected").removeEventListener(it) }
        }
        outboxListener = null
        connectedListener = null
        handler.removeCallbacks(heartbeat)
        root = null
        started = false
    }

    private fun onSignedIn(app: FirebaseApp) {
        if (started) return
        started = true
        val db = FirebaseDatabase.getInstance(app)
        val r = db.reference.child("kakao")
        root = r
        setStatus("연결됨 ✅ (앱 ${BuildConfig.VERSION_NAME})")

        // 연결이 끊겼다 다시 붙을 때마다 온라인 표시와 '끊기면 오프라인' 예약을 다시 건다.
        val device = r.child("device")
        connectedListener = db.getReference(".info/connected").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (snapshot.getValue(Boolean::class.java) != true) return
                device.child("online").onDisconnect().setValue(false)
                device.child("lastSeen").onDisconnect().setValue(ServerValue.TIMESTAMP)
                device.updateChildren(
                    mapOf(
                        "online" to true,
                        "lastSeen" to ServerValue.TIMESTAMP,
                        "listener" to (service != null),
                        "app" to BuildConfig.VERSION_NAME,
                    )
                )
            }

            override fun onCancelled(error: DatabaseError) {
                log("연결 상태 확인 오류: ${error.message}")
            }
        })
        handler.removeCallbacks(heartbeat)
        handler.postDelayed(heartbeat, 60_000)

        // 3일 지난 기록은 지운다.
        r.child("logs").orderByChild("time").endAt((System.currentTimeMillis() - 3 * 86_400_000L).toDouble())
            .get().addOnSuccessListener { old -> old.children.forEach { it.ref.removeValue() } }

        // 앱이 새로 켜지면 답장 연결이 모두 사라지므로, 지금 답장할 수 있는 방만 표시를 남긴다.
        r.child("rooms").get().addOnSuccessListener { snap ->
            val update = HashMap<String, Any>()
            for (room in snap.children) {
                val key = room.key ?: continue
                if (service?.canReply(key) != true) update["$key/canReply"] = false
            }
            if (update.isNotEmpty()) r.child("rooms").updateChildren(update)
        }

        outboxListener = r.child("outbox").addChildEventListener(object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) = handleOutbox(snapshot)
            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) {}
            override fun onChildRemoved(snapshot: DataSnapshot) {}
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) {}
            override fun onCancelled(error: DatabaseError) {
                setStatus("보낼 메시지를 읽을 수 없습니다: ${error.message} (데이터베이스 규칙의 UID 확인)")
            }
        })

        // 지난번에 앱이 꺼졌다면 그 오류를 기록으로 올린다.
        prefs().getString("lastCrash", null)?.let { crash ->
            r.child("logs").push().setValue(mapOf("time" to System.currentTimeMillis(), "msg" to "지난번 앱 꺼짐 오류:\n$crash"))
            prefs().edit().remove("lastCrash").apply()
        }

        val queued = synchronized(pending) { pending.toList().also { pending.clear() } }
        queued.forEach { it(r) }
    }

    private fun withDb(block: (DatabaseReference) -> Unit) {
        handler.post {
            val r = root
            if (r != null && started) block(r) else synchronized(pending) { pending.add(block) }
        }
    }

    /**
     * roomName 이 null 이면 방 이름을 모르는 것(단톡방인데 이름을 못 찾음)이라 기존 이름을 덮어쓰지 않는다.
     * 웹은 name 이 없을 때 fallbackName 을 보여 준다.
     */
    fun incoming(
        roomKey: String, roomName: String?, fallbackName: String, sender: String, text: String,
        time: Long, canReply: Boolean, isGroup: Boolean,
    ) = withDb { r ->
        r.child("messages").child(roomKey).push().setValue(
            mapOf("dir" to "in", "sender" to sender, "text" to text, "time" to time)
        )
        val update = hashMapOf<String, Any>(
            "fallbackName" to fallbackName,
            "lastText" to text,
            "lastSender" to sender,
            "lastTime" to time,
            "lastDir" to "in",
            "canReply" to canReply,
            "unread" to ServerValue.increment(1),
        )
        if (roomName != null) update["name"] = roomName
        if (isGroup) update["group"] = true
        r.child("rooms").child(roomKey).updateChildren(update)
        log("받음 [${roomName ?: fallbackName}] $sender: ${text.take(30)}")
    }

    fun setCanReply(roomKey: String, roomName: String?, fallbackName: String, canReply: Boolean) = withDb { r ->
        val update = hashMapOf<String, Any>("fallbackName" to fallbackName, "canReply" to canReply)
        if (roomName != null) update["name"] = roomName
        r.child("rooms").child(roomKey).updateChildren(update)
    }

    fun sendTest() {
        val name = "중계 테스트"
        incoming(roomKey(name), name, name, "태블릿", "테스트 메시지입니다", System.currentTimeMillis(), false, false)
    }

    private fun handleOutbox(snapshot: DataSnapshot) {
        val r = root ?: return
        val roomKey = snapshot.child("roomKey").getValue(String::class.java)
        val text = snapshot.child("text").getValue(String::class.java)
        val requestedAt = snapshot.child("time").getValue(Long::class.java) ?: 0L
        if (roomKey.isNullOrEmpty() || text.isNullOrEmpty()) {
            snapshot.ref.removeValue()
            return
        }
        val now = System.currentTimeMillis()
        val svc = service
        val error: String? = when {
            requestedAt > 0 && now - requestedAt > OUTBOX_MAX_AGE_MS -> "태블릿이 오래 꺼져 있어서 보내지 않았습니다"
            svc == null -> "태블릿의 알림 접근 권한이 꺼져 있습니다"
            else -> svc.sendReply(roomKey, text)
        }
        val message = hashMapOf<String, Any>(
            "dir" to "out", "sender" to "나", "text" to text, "time" to now,
            "status" to if (error == null) "sent" else "failed",
        )
        if (error != null) message["error"] = error
        r.child("messages").child(roomKey).push().setValue(message)
        if (error == null) {
            r.child("rooms").child(roomKey).updateChildren(
                mapOf("lastText" to text, "lastSender" to "나", "lastTime" to now, "lastDir" to "out")
            )
            log("보냄: ${text.take(30)}")
        } else {
            r.child("rooms").child(roomKey).child("canReply").setValue(svc?.canReply(roomKey) == true)
            log("보내기 실패: $error")
        }
        snapshot.ref.removeValue()
    }
}
