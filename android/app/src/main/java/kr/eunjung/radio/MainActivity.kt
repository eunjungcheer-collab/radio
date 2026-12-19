package kr.eunjung.radio

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** 번호판 웹 화면을 그대로 보여 주고, 저장된 이름의 스피커로 선택 창 없이 연결하는 전용 앱 */
class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private val startUrl = "https://eunjungcheer-collab.github.io/radio/"
    private lateinit var web: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var castContext: CastContext
    private lateinit var router: MediaRouter
    private lateinit var selector: MediaRouteSelector
    private val prefs by lazy { getSharedPreferences("radio", MODE_PRIVATE) }
    private var deviceName: String
        get() = prefs.getString("device", "거실 스피커") ?: "거실 스피커"
        set(v) { prefs.edit().putString("device", v).apply() }

    private var pending: Pair<Array<MediaQueueItem>, Int>? = null
    private var connecting = false
    private var failCount = 0
    private var playing = false      // 허브에서 방송이 나오는 중
    private var expectEnd = false    // 사용자가 멈추거나 끊어서 연결이 끝나는 경우
    private var lostWarned = false   // 끊김을 이미 알렸는지
    private var gen = 0
    private var backCount = 0
    private var lastBack = 0L

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) { maybeConnect() }
        override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) { maybeConnect() }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) {}
        override fun onSessionStarted(s: CastSession, id: String) { connecting = false; failCount = 0; flush() }
        override fun onSessionStartFailed(s: CastSession, e: Int) {
            connecting = false
            failCount++
            // 첫 접속이 순간적으로 실패하는 일이 잦아 조용히 두 번 더 시도하고, 그래도 안 될 때만 알림
            if (failCount <= 2) ui.postDelayed({ if (pending != null) ensureConnected() }, 1500)
            else { failCount = 0; if (pending != null) warnOnce() }
        }
        override fun onSessionEnding(s: CastSession) {}
        override fun onSessionEnded(s: CastSession, e: Int) {
            connecting = false
            if (!expectEnd && playing && !lostWarned) notify("스피커 연결이 끊겼습니다. 스피커 전원과 와이파이를 확인하고, 연결되면 번호를 다시 눌러 주세요")
            expectEnd = false; playing = false; lostWarned = false
            if (pending != null) ui.postDelayed({ ensureConnected() }, 500)
        }
        override fun onSessionResuming(s: CastSession, id: String) {}
        override fun onSessionResumed(s: CastSession, was: Boolean) {
            connecting = false; failCount = 0; flush()
            if (lostWarned) { lostWarned = false; notify("스피커에 다시 연결되었습니다") }
            // 앱을 다시 열었을 때 재생 중인 방송이 없는데 허브 연결만 남아 있으면 정리해서 허브가 시계 화면으로 돌아가게 함
            ui.postDelayed({
                val cs = castContext.sessionManager.currentCastSession
                val st = cs?.remoteMediaClient?.playerState
                if (pending == null && cs != null && cs.isConnected &&
                    (st == null || st == MediaStatus.PLAYER_STATE_IDLE || st == MediaStatus.PLAYER_STATE_UNKNOWN)) {
                    expectEnd = true; castContext.sessionManager.endCurrentSession(true)
                }
            }, 2500)
        }
        override fun onSessionResumeFailed(s: CastSession, e: Int) { connecting = false }
        override fun onSessionSuspended(s: CastSession, r: Int) {
            if (playing && !expectEnd && !lostWarned) { lostWarned = true; notify("스피커 연결이 끊겼습니다. 스피커 전원과 와이파이를 확인해 주세요. 방송이 안 나오면 연결된 뒤 번호를 다시 눌러 주세요") }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tts = TextToSpeech(this, this)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), 1)
        }

        castContext = CastContext.getSharedInstance(this)
        router = MediaRouter.getInstance(this)
        selector = MediaRouteSelector.Builder()
            .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
            .build()

        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(0xFF000000.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Native")
        web.loadUrl(startUrl)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {   // 실수로 나가지 않게: 3초 안에 3번 눌러야 폰 홈 화면으로 나감
                val now = System.currentTimeMillis()
                backCount = if (now - lastBack < 3000) backCount + 1 else 1
                lastBack = now
                if (backCount >= 3) { backCount = 0; moveTaskToBack(true) }
            }
        })
        hideBars()
    }

    private fun hideBars() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideBars() }

    override fun onStart() {
        super.onStart()
        router.addCallback(selector, routeCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        castContext.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
        ui.postDelayed({ maybeConnect() }, 1500)   // 앱을 열면 저장된 스피커에 미리 연결
    }

    override fun onStop() {
        router.removeCallback(routeCallback)
        castContext.sessionManager.removeSessionManagerListener(sessionListener, CastSession::class.java)
        super.onStop()
    }

    private var lastVol = 0L
    private var lastVolKey = 0
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
        if ((e.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) &&
            e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            val now = System.currentTimeMillis()
            if (now - lastVol < 700 && lastVolKey == e.keyCode) {   // 같은 볼륨 버튼 두 번 빠르게
                lastVol = 0L
                val dir = if (e.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) "up" else "down"   // 위=멈춤, 아래=폰 홈으로 나가기
                ui.post { web.evaluateJavascript("window.onVol && window.onVol('" + dir + "')", null) }
                return true
            }
            lastVol = now; lastVolKey = e.keyCode
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) { tts?.language = Locale.KOREAN; ttsReady = true }
    }

    // ---------- 허브 연결 ----------
    private fun findRoute(): MediaRouter.RouteInfo? =
        router.routes.firstOrNull { !it.isDefault && it.matchesSelector(selector) && it.name == deviceName }

    private fun maybeConnect() {
        if (pending == null) return   // 틀 방송이 없으면 연결하지 않음(끊은 뒤 허브가 다시 붙지 않게)
        val s = castContext.sessionManager.currentCastSession
        if (s != null && s.isConnected && s.castDevice?.friendlyName == deviceName) return
        ensureConnected()
    }

    private fun ensureConnected() {
        val sess = castContext.sessionManager.currentCastSession
        if (sess != null && sess.isConnected) {
            if (sess.castDevice?.friendlyName == deviceName) { flush(); return }
            expectEnd = true; castContext.sessionManager.endCurrentSession(true)   // 다른 스피커에 붙어 있으면 끊고 다시 연결
            return
        }
        if (connecting) return
        val route = findRoute() ?: return   // 아직 못 찾았으면 라우트가 발견될 때 다시 시도
        connecting = true
        router.selectRoute(route)
        ui.postDelayed({ connecting = false }, 8000)
    }

    private var warned = 0
    private fun warnOnce() {
        if (pending == null) return
        warned++
        notify("스피커에 연결되지 않습니다. 스피커 전원과 와이파이가 켜져 있는지 확인해 주세요. 연결되면 자동으로 방송이 나옵니다")
        // 연결될 때까지 40초마다 최대 3번 더 알려 줌
        if (warned < 4) { val my = gen; ui.postDelayed({ if (my == gen && pending != null) warnOnce() }, 40000) }
    }

    private fun flush() {
        val p = pending ?: return
        val client = castContext.sessionManager.currentCastSession?.remoteMediaClient ?: return
        pending = null; playing = true; lostWarned = false
        if (warned > 0) { warned = 0; notify("스피커에 연결되었습니다. 방송을 시작합니다") }
        @Suppress("DEPRECATION")
        client.queueLoad(p.first, p.second, MediaStatus.REPEAT_MODE_REPEAT_ALL, null)
    }

    private fun notify(msg: String) {
        ui.post { web.evaluateJavascript("window.onNative && window.onNative(" + JSONObject.quote(msg) + ")", null) }
    }

    inner class Bridge {
        @JavascriptInterface fun speak(text: String) {
            ui.post { if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "r") }
        }

        @JavascriptInterface fun loadQueue(json: String, start: Int) {
            val arr = JSONArray(json)
            val items = Array(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val md = MediaMetadata(MediaMetadata.MEDIA_TYPE_GENERIC)
                md.putString(MediaMetadata.KEY_TITLE, o.optString("title"))
                md.putString(MediaMetadata.KEY_SUBTITLE, o.optString("sub"))
                val info = MediaInfo.Builder(o.getString("url"))
                    .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
                    .setContentType(o.optString("type", "audio/mpeg"))
                    .setMetadata(md).build()
                MediaQueueItem.Builder(info).setAutoplay(true).build()
            }
            ui.post {
                pending = Pair(items, start)
                val my = ++gen; warned = 0
                ensureConnected()
                ui.postDelayed({ if (my == gen && pending != null) warnOnce() }, 20000)
            }
        }

        // 웹 화면이 못 받아오는 주소(MBC 등)를 앱이 대신 받아 글자로 돌려줌
        @JavascriptInterface fun fetchText(u: String): String {
            return try {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 6000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                c.setRequestProperty("Referer", "https://www.imbc.com/")
                val body = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect(); body.take(400000)
            } catch (e: Exception) { "" }
        }

        @JavascriptInterface fun exit() { ui.post { moveTaskToBack(true) } }

        @JavascriptInterface fun stop() {
            ui.post {
                pending = null; gen++; warned = 0; expectEnd = true; playing = false
                castContext.sessionManager.currentCastSession?.remoteMediaClient?.stop()
                // 멈추면 허브 연결도 끝내서 허브가 원래 대기화면(시계)으로 돌아가게 함. 다음 방송 선택 때 자동으로 다시 연결됨
                ui.postDelayed({ castContext.sessionManager.endCurrentSession(true) }, 400)
            }
        }

        @JavascriptInterface fun disconnect() {
            ui.post { pending = null; gen++; warned = 0; expectEnd = true; playing = false; castContext.sessionManager.endCurrentSession(true) }
        }

        @JavascriptInterface fun listDevices(): String {
            val a = JSONArray()
            router.routes.filter { !it.isDefault && it.matchesSelector(selector) }.map { it.name }.distinct().forEach { a.put(it) }
            return a.toString()
        }

        @JavascriptInterface fun getDevice(): String = deviceName

        @JavascriptInterface fun setDevice(name: String) {
            ui.post { deviceName = name; connecting = false; ensureConnected() }
        }
    }
}
