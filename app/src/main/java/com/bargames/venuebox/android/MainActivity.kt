package com.bargames.venuebox.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.SystemClock
import android.view.Display
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import androidx.webkit.ScriptHandler
import com.bargames.venuebox.client.Mode
import com.bargames.venuebox.client.bestMode
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import com.bargames.venuebox.client.ANNOUNCEMENT_BACKGROUND
import com.bargames.venuebox.client.ANNOUNCEMENT_TEXT
import com.bargames.venuebox.client.AnnouncementPlace
import com.bargames.venuebox.client.CAPTION_FADE_MS
import com.bargames.venuebox.client.announcementBarMetrics
import com.bargames.venuebox.client.announcementPlace
import com.bargames.venuebox.client.cssColor
import com.bargames.venuebox.client.announcementScript
import com.bargames.venuebox.client.captionScript
import com.bargames.venuebox.client.checkPin
import com.bargames.venuebox.client.hashPin
import com.bargames.venuebox.client.kioskAllows
import com.bargames.venuebox.client.origin
import com.bargames.venuebox.client.validPin
import com.bargames.venuebox.protocol.ScreenCookie
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.bargames.venuebox.BuildConfig
import com.bargames.venuebox.client.ClientStatus
import com.bargames.venuebox.protocol.BoxAddress
import com.bargames.venuebox.protocol.BoxMsg
import com.bargames.venuebox.protocol.ClientMsg
import com.bargames.venuebox.protocol.DataUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * The one screen: a full-screen WebView showing what the box sends, a status page (pairing
 * code, "connecting…") when it shows nothing, and a D-pad settings panel (BACK or MENU).
 */
class MainActivity : Activity(), ScreenUi {
    private val ctl get() = controller
    private val handler = Handler(Looper.getMainLooper())
    private val scope = MainScope()

    private lateinit var root: FrameLayout
    private lateinit var webHolder: FrameLayout
    private var web: WebView? = null
    private lateinit var statusBox: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusCode: TextView
    private lateinit var statusDetail: TextView
    private lateinit var identifyView: TextView

    private lateinit var panel: ScrollView
    private lateinit var panelStatus: TextView
    private lateinit var foundList: LinearLayout
    private lateinit var searchButton: Button
    private lateinit var addressInput: EditText
    private lateinit var addressMsg: TextView
    private lateinit var nameInput: EditText
    private lateinit var autostartNote: TextView
    private lateinit var grantButton: Button
    private val home by lazy { HomeMode(this) }
    /** Box 0.28.0 "video": full screen over the page, which keeps running underneath. */
    private val video by lazy { VideoPlayer(this, root, ctl.http, scope, ::sendVideo).also { it.onViews = ::onVideoViews } }
    private lateinit var homeSection: LinearLayout
    private lateinit var homeNote: TextView
    private lateinit var homeToggle: Button
    private lateinit var homeChoose: Button
    private lateinit var firstButton: Button

    /** The URL the box asked for; null → off. */
    private var url: String? = null
    private var title: String? = null
    /** The page failed: the status page shows the error until the retry. */
    private var failed = false
    private var state = "off"
    private var detail: String? = null
    private val retry = Runnable { if (url != null) load() }
    /** Box 0.40.0: the live caption on screen (null: none). Never logged or stored. */
    private var caption: BoxMsg.Caption? = null
    /** The caption bar comes down 8 s after the last caption message. */
    private val captionFade = Runnable {
        caption = null
        drawCaption()
    }
    /** Box 0.47.0: the announcement's `until` passed (the box may not send a clear). */
    private val announcementEnd = Runnable { drawAnnouncement() }
    private val hideIdentify = Runnable { identifyView.visibility = View.GONE }
    private var panelShownForNoBox = false
    /** The 1920-px viewport is injected at document start (else after load, see [viewportJs]). */
    private var docStartViewport = false
    private var viewportScript: ScriptHandler? = null
    private var viewportScriptJs: String? = null
    /** The current WebView was built in touch mode (keyboard flag, taps, box-only links). */
    private var touchWeb = false
    private var docStartTouch = false
    /** What touch mode injects into each page (null: touch mode off, nothing). */
    private var touchJs: String? = null
    private lateinit var touchNote: TextView
    private lateinit var touchToggle: Button
    private lateinit var keyboardNote: TextView
    private lateinit var keyboardToggle: Button
    /** Box 0.36.0: the box's show said touch (staff switched Touch on for this screen). */
    private var boxTouch = false
    /** Counts shows: a cookie callback only loads the page if no newer show came meanwhile. */
    private var showGen = 0
    /** Kiosk lock: unlocked with the PIN until the settings panel closes (app-wide: a new instance keeps it). */
    private var unlocked: Boolean
        get() = ctl.kioskUnlocked
        set(v) { ctl.kioskUnlocked = v }
    private lateinit var corner: View
    private lateinit var lockSection: LinearLayout
    private lateinit var lockNote: TextView
    private lateinit var pinInput: EditText
    private lateinit var lockToggle: Button
    private lateinit var ownerButton: Button

    /** The current page came from a data: URL (loaded with base about:blank). */
    private var dataPage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        setContentView(root)
        immersive()
        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) refitViewport()
        }
        pickDisplayMode()
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, handler)
        ctl.start()
        ctl.ui = this
        ctl.showing?.let { show(it) }
        handler.post { debugShow(intent) } // after onStart, like a message from the box
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugShow(intent)
    }

    /**
     * Debug builds only: adb shell am start -n <pkg>/.android.MainActivity --es debugShow <url>,
     * or a video op as the box sends it: --es debugVideo play --es url <url> [--es mime ...]
     * [--es startAt 30]; --es debugVideo pause|resume|stop|status; --es debugVideo seek --es position 600.
     */
    private fun debugShow(i: Intent?) {
        if (!BuildConfig.DEBUG || i == null) return
        i.getStringExtra("debugShow")?.let { onBoxMessage(BoxMsg.Show(SCREEN_ID, it, "native-url", "debug")) }
        i.removeExtra("debugShow")
        if (i.hasExtra("debugCaps")) Log.i(TAG, "screen: ${ctl.screen().toJson()}; remote keys: ${ctl.remoteKeys()}; video: ${ctl.videoCaps?.toJson()}")
        i.getStringExtra("debugKey")?.let { onBoxMessage(BoxMsg.Key(SCREEN_ID, it)) }
        // A whole box message as JSON (show with touch/cookie, cookie, …), through the Controller like a real one.
        i.getStringExtra("debugMsg")?.let { ctl.debugMessage(it) }
        i.removeExtra("debugMsg")
        i.removeExtra("debugKey")
        val op = i.getStringExtra("debugVideo") ?: return
        i.removeExtra("debugVideo")
        // --es tracks '<play tracks JSON>'; --es id <track id> (subtitle: "null" = off)
        val tracks = i.getStringExtra("tracks")?.let { com.bargames.venuebox.protocol.Tracks.parse(org.json.JSONObject(it)) }
        onBoxMessage(
            BoxMsg.Video(
                SCREEN_ID, "debug-${System.currentTimeMillis() % 100000}", op,
                url = i.getStringExtra("url"), title = i.getStringExtra("title") ?: "Debug video",
                mime = i.getStringExtra("mime"), poster = i.getStringExtra("poster"),
                startAt = i.getStringExtra("startAt")?.toDoubleOrNull(), position = i.getStringExtra("position")?.toDoubleOrNull(),
                tracks = tracks, trackId = i.getStringExtra("id")?.takeIf { it != "null" },
            ),
        )
    }

    /** video-reply / video-state to the box (never carries the link; debug builds log them). */
    private fun sendVideo(msg: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, "→ $msg")
        ctl.send(msg)
    }

    override fun onResume() {
        super.onResume()
        immersive()
        refreshPanel()
        // Unlocked with the PIN (Android may bring up a fresh instance as the lock stops): settings stay open.
        if (ctl.config.kioskLock && unlocked && panel.visibility != View.VISIBLE) showPanel(true)
        if (panel.visibility != View.VISIBLE) enforceLock()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refitViewport()
    }

    // ---------------------------------------------------------------- display

    /** The TV switched modes (e.g. to 4K after [pickDisplayMode]): rescale and tell the box. */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val s = ctl.screen()
            if (s.w == reportedW && s.h == reportedH) return
            reportedW = s.w
            reportedH = s.h
            Log.i(TAG, "display now ${s.w}x${s.h}@${s.hz}")
            ctl.send(ClientMsg.screens(listOf(s)))
            refitViewport()
        }
    }
    private var reportedW = 0
    private var reportedH = 0

    /**
     * Asks for the TV's sharpest mode (4K on a 4K TV, at the same refresh rate; see [bestMode]).
     * Pages stay 1920x1080 CSS px, scaled to fit, but render with the panel's pixels where the
     * device draws apps at that size. Only a hint: Android or the device may keep the mode.
     */
    @Suppress("DEPRECATION")
    private fun pickDisplayMode() {
        val d = windowManager.defaultDisplay ?: return
        fun Display.Mode.m() = Mode(modeId, physicalWidth, physicalHeight, refreshRate)
        val cur = d.mode
        reportedW = ctl.screen().w
        reportedH = ctl.screen().h
        Log.i(TAG, "display ${cur.physicalWidth}x${cur.physicalHeight}@${cur.refreshRate}; modes " +
            d.supportedModes.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}" })
        val best = bestMode(d.supportedModes.map { it.m() }, cur.m()) ?: return
        Log.i(TAG, "asking for ${best.w}x${best.h}@${best.hz}")
        window.attributes = window.attributes.also { it.preferredDisplayModeId = best.id }
    }

    /** Re-pins the viewport when the surface's size or density changed (live, no reload). */
    private fun refitViewport() {
        val w = web ?: return
        val js = viewportJs()
        if (js == viewportScriptJs) return
        Log.i(TAG, "viewport refit")
        viewportScriptJs = js
        viewportScript?.remove()
        if (docStartViewport) viewportScript = WebViewCompat.addDocumentStartJavaScript(w, js, setOf("*"))
        if (url != null && !failed) w.evaluateJavascript(js, null)
    }

    /** Out of sight (another app, home): a video stops rather than playing to nobody. */
    override fun onStop() {
        onScreen = false
        if (video.isOpen) video.close(tell = true)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        onScreen = true
    }

    /** Started and not hidden by another app: a video can play. */
    private var onScreen = false

    /** The identify banner and the settings panel stay above the video player. */
    private fun keepOnTop() {
        if (identifyView.visibility == View.VISIBLE) identifyView.bringToFront()
        if (panel.visibility == View.VISIBLE) panel.bringToFront()
        if (corner.visibility == View.VISIBLE) corner.bringToFront()
    }

    override fun onDestroy() {
        video.close(tell = true)
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        if (ctl.ui === this) ctl.ui = null
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        web?.destroy()
        web = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- box → screen

    override fun onStatus(s: ClientStatus) {
        renderStatus()
        refreshPanel()
        if (s is ClientStatus.Connected) {
            reportState(force = true)
            panelShownForNoBox = false
        }
    }

    override fun onDiscovery() {
        renderStatus()
        refreshPanel()
        // No box picked by itself (none or several found): let staff choose or type it, once.
        if (ctl.client.current is ClientStatus.NoBox && !ctl.searching && !panelShownForNoBox &&
            ctl.found.count { it.url != null } != 1
        ) {
            panelShownForNoBox = true
            showPanel(true)
        }
    }

    override fun onBoxMessage(m: BoxMsg) {
        when (m) {
            is BoxMsg.Video -> if (m.op == "play" && !onScreen) {
                sendVideo(ClientMsg.videoReply(m.requestId, false, "error", "the app isn't on screen (another app is open)"))
            } else {
                video.handle(m)
                if (video.isOpen) keepOnTop()
            }
            is BoxMsg.Show -> if (m.screen == SCREEN_ID) {
                // A new show closes the video player (the page comes back, then changes).
                if (video.isOpen) video.close(tell = true)
                // The box sends native-url (idle pages too, usually as data: URLs). Any other kind
                // that's a URL is opened as well; only hls needs a player this app doesn't have.
                if (m.kind == "hls") {
                    ctl.send(ClientMsg.state(SCREEN_ID, m.url, "error", "this app can't play ${m.kind}"))
                } else {
                    show(m)
                }
            }
            is BoxMsg.Key -> if (m.screen == SCREEN_ID) boxKey(m.key)
            is BoxMsg.Cookie -> if (m.screen == SCREEN_ID) setCookie(m.cookie, null) // renewed: no reload
            is BoxMsg.Off -> if (m.screen == SCREEN_ID) {
                if (video.isOpen) video.close(tell = true)
                setCaption(null)
                off()
                drawAnnouncement() // the Controller dropped it
            }
            is BoxMsg.Caption -> if (m.screen == SCREEN_ID) setCaption(m)
            is BoxMsg.Announcement -> if (m.screen == SCREEN_ID) drawAnnouncement() // the Controller keeps it
            is BoxMsg.Reload -> if (m.screen == SCREEN_ID) reload()
            is BoxMsg.Identify -> if (m.screen == SCREEN_ID) identify(m.label)
            is BoxMsg.PreviewRequest -> if (m.screen == SCREEN_ID) preview(m.requestId)
            else -> {}
        }
    }

    /**
     * Box 0.29.0: a key from the box's remote. While a video plays it drives the player (arrows
     * move in its menu); otherwise it goes to the page as that key (Select = Enter, Back = Escape).
     */
    private fun boxKey(key: String) {
        val volume = when (key) {
            "VolumeUp" -> AudioManager.ADJUST_RAISE
            "VolumeDown" -> AudioManager.ADJUST_LOWER
            "VolumeMute" -> AudioManager.ADJUST_TOGGLE_MUTE
            else -> null
        }
        if (volume != null) {
            // The device's own volume, for pages and videos alike. Where the TV owns it (fixed
            // volume over HDMI), Android passes the change on to the TV by CEC where it can.
            (getSystemService(AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, volume, AudioManager.FLAG_SHOW_UI)
            handler.removeCallbacks(reportVolume)
            handler.postDelayed(reportVolume, 300)
            return
        }
        val code = when (key) {
            "Up" -> KeyEvent.KEYCODE_DPAD_UP
            "Down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "Left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "Right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "Select" -> KeyEvent.KEYCODE_DPAD_CENTER
            "Back" -> KeyEvent.KEYCODE_BACK
            "Play" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "Rev" -> KeyEvent.KEYCODE_MEDIA_REWIND
            "Fwd" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            else -> {
                Log.i(TAG, "ignoring remote key '$key'")
                return
            }
        }
        if (video.isOpen) return press(code) { video.onKey(it) }
        val w = web ?: return
        if (url == null || failed) return
        val pageCode = when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER -> KeyEvent.KEYCODE_ENTER
            KeyEvent.KEYCODE_BACK -> KeyEvent.KEYCODE_ESCAPE
            else -> code
        }
        press(pageCode) { w.dispatchKeyEvent(it) }
    }

    private fun press(code: Int, to: (KeyEvent) -> Unit) {
        val t = SystemClock.uptimeMillis()
        to(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        to(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    private fun show(m: BoxMsg.Show) {
        val scheme = Uri.parse(m.url).scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "data") {
            setState("error", "the box sent a non-web URL")
            return
        }
        Log.i(TAG, "show ${m.title ?: ""}${if (m.touch) " (touch)" else ""}")
        url = m.url
        title = m.title
        boxTouch = m.touch
        val gen = ++showGen
        // Touch on or off (the box sends the same page again): a WebView built for it.
        val go = { if (gen == showGen) if (web != null && wantTouch() != touchWeb) rebuildWeb() else load() }
        val c = m.cookie
        if (c != null && (scheme == "http" || scheme == "https")) setCookie(c, go) else go()
    }

    /** Touch mode: staff switched Touch on for this screen (box 0.36.0), or it's always on here. */
    private fun wantTouch() = boxTouch || ctl.config.touchMode

    /**
     * Box 0.36.0: the screen cookie, set (and flushed) before the page loads ([then]), so the
     * venue's apps know this is one of the box's screens. Its value is never logged.
     */
    private fun setCookie(c: ScreenCookie, then: (() -> Unit)?) {
        val cm = CookieManager.getInstance()
        var done = false
        val finish = Runnable {
            if (!done) {
                done = true
                cm.flush()
                then?.invoke()
            }
        }
        try {
            cm.setCookie(c.url, c.header()) { ok ->
                Log.i(TAG, "screen cookie ${if (ok) "set" else "NOT accepted"} for ${origin(c.url)}")
                handler.post(finish)
            }
            handler.postDelayed(finish, 2000) // never hold the page back for long
        } catch (e: Exception) {
            Log.w(TAG, "screen cookie failed (${e.javaClass.simpleName})")
            finish.run()
        }
    }

    private fun off() {
        Log.i(TAG, "off")
        url = null
        title = null
        failed = false
        handler.removeCallbacks(retry)
        dataPage = false
        web?.loadUrl("about:blank")
        renderStatus()
        setState("off")
    }

    // ---------------------------------------------------------------- captions, announcements

    /** A caption message (each is the whole state); null or empty takes the bar down. */
    private fun setCaption(m: BoxMsg.Caption?) {
        handler.removeCallbacks(captionFade)
        caption = m?.takeIf { !it.empty }
        if (caption != null) handler.postDelayed(captionFade, CAPTION_FADE_MS)
        drawCaption()
    }

    /** The page the bars go on (not the status page, not a failed load). */
    private fun overlayPage(): WebView? = web?.takeIf { url != null && !failed }

    private fun drawCaption() {
        overlayPage()?.evaluateJavascript(captionScript(caption, System.currentTimeMillis()), null)
    }

    /** Draws the Controller's announcement (or takes it down); drawing the same one again changes nothing. */
    private fun drawAnnouncement() {
        handler.removeCallbacks(announcementEnd)
        val now = System.currentTimeMillis()
        val a = ctl.announcement?.takeIf { it.live(now) }
        a?.until?.let { handler.postDelayed(announcementEnd, it - now + 50) }
        overlayPage()?.evaluateJavascript(announcementScript(a, now), null)
        placeAnnouncement()
    }

    /** Box 0.48.0: the announcement above a playing video (the page's copy is under the video). */
    private var annBar: TextView? = null

    /**
     * Shows the native bar while a video is open and an announcement is up; hides it otherwise
     * (the page's bar, drawn all along, is then what shows). Same look as the page's bar. It
     * takes no focus or input, and leaves the player alone.
     */
    private fun placeAnnouncement() {
        val now = System.currentTimeMillis()
        val a = ctl.announcement
        if (a == null || announcementPlace(a, now, video.isOpen) != AnnouncementPlace.OVER_VIDEO) {
            annBar?.visibility = View.GONE
            video.bottomInset = 0
            return
        }
        val bar = annBar ?: TextView(this).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
        }.also {
            annBar = it
            root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val m = announcementBarMetrics(root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
        if (bar.textSize != m.textPx) bar.setTextSize(TypedValue.COMPLEX_UNIT_PX, m.textPx)
        if (bar.paddingTop != m.padV || bar.paddingLeft != m.padH) bar.setPadding(m.padH, m.padV, m.padH, m.padV)
        bar.setLineSpacing(0f, 1.07f) // ≈ the page's line-height 1.25
        bar.setBackgroundColor(cssColor(a.background) ?: cssColor(ANNOUNCEMENT_BACKGROUND)!!)
        bar.setTextColor(cssColor(a.textColor) ?: cssColor(ANNOUNCEMENT_TEXT)!!)
        if (bar.text.toString() != a.text) bar.text = a.text
        val lp = bar.layoutParams as FrameLayout.LayoutParams
        val g = if (a.bottom) Gravity.BOTTOM else Gravity.TOP
        if (lp.gravity != g) {
            lp.gravity = g
            bar.layoutParams = lp
        }
        if (bar.visibility != View.VISIBLE) {
            // Over the player's views (a menu opened later may go over it); the panel stays on top.
            bar.visibility = View.VISIBLE
            bar.bringToFront()
            keepOnTop()
        }
        if (a.bottom) bar.post { if (bar.visibility == View.VISIBLE) video.bottomInset = bar.height } else video.bottomInset = 0
    }

    /** The player's views came or went: the bar moves above them, or back to the page. */
    private fun onVideoViews() {
        annBar?.visibility = View.GONE // shown again (and brought to the front) if still due
        placeAnnouncement()
    }

    /** A new page has no bars: draw what's up again. */
    private fun redrawOverlays() {
        if (ctl.announcement != null) drawAnnouncement()
        if (caption != null) drawCaption()
    }

    private fun reload() {
        if (url != null) load() else renderStatus()
    }

    private fun load() {
        val u = url ?: return
        handler.removeCallbacks(retry)
        failed = false
        val w = web ?: createWeb()
        renderStatus()
        setState("loading")
        val data = if (u.startsWith("data:", ignoreCase = true)) DataUrl.parse(u) else null
        dataPage = data != null
        if (data != null) {
            // The box's idle page is a data: URL; long ones are unreliable through loadUrl.
            w.loadDataWithBaseURL(null, data.text, data.mime, "utf-8", null)
        } else {
            w.loadUrl(u)
        }
    }

    /** The big keyboard's one page hook: put Android's keyboard away (see [KEYBOARD_JS]). */
    private inner class TouchBridge {
        @JavascriptInterface
        fun hideKeyboard() {
            handler.post {
                val w = web ?: return@post
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(w.windowToken, 0)
            }
        }
    }


    /** Touch mode changed: a fresh WebView, so the keyboard flag is there (or not) from the start. */
    private fun rebuildWeb() {
        web?.let {
            webHolder.removeView(it)
            it.destroy()
        }
        web = null
        viewportScript = null
        viewportScriptJs = null
        createWeb()
        if (url != null) load()
    }

    /** about:blank is our own "off" page, unless a data: page was loaded (it has that URL too). */
    private fun ours(pageUrl: String?) = pageUrl == "about:blank" && !dataPage

    private fun failed(why: String, retryMs: Long = 10_000) {
        Log.w(TAG, "page failed: $why")
        failed = true
        setState("error", why)
        renderStatus()
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, retryMs)
    }

    /** Flashes the screen's name over whatever it shows (which TV is which). */
    private fun identify(label: String?) {
        identifyView.text = label ?: ctl.labels[SCREEN_ID] ?: ctl.defaultName()
        identifyView.visibility = View.VISIBLE
        identifyView.bringToFront()
        handler.removeCallbacks(hideIdentify)
        handler.postDelayed(hideIdentify, 6000)
    }

    // ---------------------------------------------------------------- state

    private fun setState(status: String, why: String? = null) {
        val changed = status != state || why != detail
        state = status
        detail = why
        if (changed) reportState()
    }

    private fun reportState(force: Boolean = false) {
        if (!force && !ctl.client.connected) return
        val u = url
        ctl.send(ClientMsg.state(SCREEN_ID, u ?: "", if (u == null) "off" else state, detail ?: volumeDetail))
    }

    /** "Volume 8/15" once the box's remote changed it (only where the volume is the app's own). */
    private var volumeDetail: String? = null

    private val reportVolume = Runnable {
        if (!ctl.volumeIsOurs()) return@Runnable
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val s = AudioManager.STREAM_MUSIC
        val v = if (am.isStreamMute(s)) "Muted" else "Volume ${am.getStreamVolume(s)}/${am.getStreamMaxVolume(s)}"
        if (v != volumeDetail) {
            volumeDetail = v
            reportState()
        }
    }

    // ---------------------------------------------------------------- previews

    /** A JPEG of what the screen shows, base64, ≲200 KB. */
    private fun preview(requestId: String) {
        // A video plays on its own surface, which the window copy leaves out: copy that instead.
        val sv = video.surface?.takeIf { it.width > 0 && it.height > 0 && it.holder.surface.isValid }
        if (sv != null) {
            val vb = Bitmap.createBitmap(sv.width, sv.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(sv, vb, { r ->
                    if (r != PixelCopy.SUCCESS) return@request vb.recycle().also { previewWindow(requestId) }
                    scope.launch {
                        val jpeg = withContext(Dispatchers.Default) { encode(vb) }
                        vb.recycle()
                        ctl.send(
                            if (jpeg != null) ClientMsg.preview(requestId, SCREEN_ID, jpeg, null)
                            else ClientMsg.preview(requestId, SCREEN_ID, null, "preview too large"),
                        )
                    }
                }, handler)
                return
            } catch (_: Exception) {
                vb.recycle()
            }
        }
        previewWindow(requestId)
    }

    private fun previewWindow(requestId: String) {
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) {
            ctl.send(ClientMsg.preview(requestId, SCREEN_ID, null, "nothing to capture yet"))
            return
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val loc = IntArray(2).also { root.getLocationInWindow(it) }
        val done = { ok: Boolean ->
            if (!ok) root.draw(Canvas(bmp)) // fallback: misses video/WebGL, but shows the page
            scope.launch {
                val jpeg = withContext(Dispatchers.Default) { encode(bmp) }
                bmp.recycle()
                ctl.send(
                    if (jpeg != null) ClientMsg.preview(requestId, SCREEN_ID, jpeg, null)
                    else ClientMsg.preview(requestId, SCREEN_ID, null, "preview too large"),
                )
            }
        }
        try {
            PixelCopy.request(window, Rect(loc[0], loc[1], loc[0] + w, loc[1] + h), bmp, { r -> done(r == PixelCopy.SUCCESS) }, handler)
        } catch (e: Exception) {
            done(false)
        }
    }

    private fun encode(src: Bitmap): String? {
        for ((width, quality) in listOf(960 to 70, 960 to 50, 640 to 50, 480 to 40)) {
            val scaled = if (src.width > width) Bitmap.createScaledBitmap(src, width, src.height * width / src.width, true) else src
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (scaled !== src) scaled.recycle()
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            if (b64.length <= MAX_PREVIEW_B64) return b64
        }
        return null
    }

    // ---------------------------------------------------------------- WebView

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun createWeb(): WebView {
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.settings.setSupportZoom(false)
        // TV pages are laid out at 1920x1080 CSS px everywhere (desktop client, AirPlay/Roku
        // Chromium), then scaled to the panel: a 1080p xhdpi TV would otherwise give 960x540.
        w.settings.useWideViewPort = true
        w.settings.loadWithOverviewMode = true
        // No pinch zoom (the viewport also pins min = max scale) and no pop-up windows:
        // multiple windows on + onCreateWindow → false drops window.open / target=_blank.
        w.settings.builtInZoomControls = false
        w.settings.displayZoomControls = false
        w.settings.setSupportMultipleWindows(true)
        w.settings.javaScriptCanOpenWindowsAutomatically = false
        val touch = wantTouch()
        val bigKeyboard = touch && ctl.config.bigKeyboard
        touchWeb = touch
        docStartTouch = false
        // Touch mode: GameKit reads these before the page's scripts run. Shared screen always;
        // the big keyboard (and its IME-hiding bridge) only when staff chose it.
        touchJs = if (touch) SHARED_SCREEN_JS + (if (bigKeyboard) KEYBOARD_JS else "") else null
        if (bigKeyboard) w.addJavascriptInterface(TouchBridge(), "VenueboxTouch")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            viewportScriptJs = viewportJs()
            viewportScript = WebViewCompat.addDocumentStartJavaScript(w, viewportScriptJs!!, setOf("*"))
            docStartViewport = true
            touchJs?.let {
                WebViewCompat.addDocumentStartJavaScript(w, it, setOf("*"))
                docStartTouch = true
            }
        }
        w.setBackgroundColor(Color.BLACK)
        // Display only: the D-pad stays with the app (BACK/MENU open the settings panel).
        // Touch mode: the page takes taps and focus (its fields use GameKit's keyboard).
        w.isFocusable = touch
        w.isFocusableInTouchMode = touch
        // Not a kiosk: a screen nobody touches ignores taps (a stray touch on a touch TV changes nothing).
        w.setOnTouchListener { _, _ -> !touchWeb }
        w.isLongClickable = false
        w.setOnLongClickListener { true }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                // intent:, tel:, market: … never leave the app.
                if (target.scheme?.lowercase() !in WEB_SCHEMES) return true
                if (!touchWeb || !request.isForMainFrame || request.isRedirect) return false
                // Touch mode (a kiosk): a tap stays on the shown page's origin.
                if (kioskAllows(target.toString(), url, ctl.config.box)) return false
                Log.i(TAG, "touch mode: blocked a link to ${target.host}")
                return true
            }

            override fun onPageCommitVisible(view: WebView, pageUrl: String?) {
                if (!docStartViewport && !ours(pageUrl)) view.evaluateJavascript(viewportJs(), null)
                if (!ours(pageUrl) && view === web) redrawOverlays()
            }

            override fun onPageStarted(view: WebView, pageUrl: String?, favicon: Bitmap?) {
                if (!docStartTouch && !ours(pageUrl)) touchJs?.let { view.evaluateJavascript(it, null) }
                if (url != null && !failed && !ours(pageUrl)) setState("loading")
            }

            override fun onPageFinished(view: WebView, pageUrl: String?) {
                if (ours(pageUrl) || url == null || failed) return
                if (!docStartViewport) view.evaluateJavascript(viewportJs(), null)
                view.evaluateJavascript(HIDE_CURSOR_JS, null)
                if (view === web) redrawOverlays()
                view.evaluateJavascript(METRICS_JS) { Log.i(TAG, "page metrics: $it") }
                setState("playing")
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && url != null) failed("${error.description} (${error.errorCode})")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && url != null && response.statusCode >= 400) failed("the box answered ${response.statusCode}")
            }

            override fun onRenderProcessGone(view: WebView, d: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "page renderer gone (crash=${d.didCrash()})")
                webHolder.removeView(view)
                view.destroy()
                if (web === view) web = null
                if (url != null) {
                    createWeb()
                    failed("page crashed", 2000)
                }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (BuildConfig.DEBUG) Log.d(TAG, "page: ${m.message()}")
                return true
            }

            // Pop-ups (window.open, target=_blank) are dropped.
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?) = false

            // No grey "play" poster on videos before they start.
            override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        webHolder.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        return w
    }

    /**
     * Pins every page's viewport to 1920 CSS px wide, scaled to fit the panel: a 1080p TV at
     * density 2 gets scale 0.5 (1 CSS px = 1 pixel), a 4K TV at density 4 renders 1920 CSS px
     * at device scale 2. Also rewrites viewport tags the page adds later.
     */
    @Suppress("DEPRECATION")
    private fun viewportJs(): String {
        // The page's real surface once laid out (it re-fits on every size change): the display
        // metrics can report the panel's pixels with the surface's density when the two differ
        // (a 4K surface measured as 1920), which would halve the scale.
        val wPx = maxOf(root.width, root.height).takeIf { it > 0 }
            ?: android.util.DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }.let { maxOf(it.widthPixels, it.heightPixels) }
        val scale = (wPx / resources.displayMetrics.density) / CSS_WIDTH
        val s = String.format(java.util.Locale.US, "%.4f", scale)
        val content = "width=$CSS_WIDTH, initial-scale=$s, minimum-scale=$s, maximum-scale=$s, user-scalable=no"
        // The target lives in window.__vbVp so running the script again (a refit) updates the one
        // observer instead of adding a second one that would fight the first over the tag.
        return """(function(){window.__vbVp='$content';if(window.__vbFix){window.__vbFix();return;}""" +
            """function fix(){var C=window.__vbVp,r=document.documentElement;if(!r)return;""" +
            """var ms=document.querySelectorAll('meta[name=viewport]');if(!ms.length){var m=document.createElement('meta');m.name='viewport';""" +
            """(document.head||r).appendChild(m);ms=[m];}for(var i=0;i<ms.length;i++)if(ms[i].content!==C)ms[i].content=C;}""" +
            """window.__vbFix=fix;fix();new MutationObserver(fix).observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});})();"""
    }

    // ---------------------------------------------------------------- status page

    private fun renderStatus() {
        val showingPage = url != null && !failed
        webHolder.visibility = if (showingPage) View.VISIBLE else View.INVISIBLE
        val view: Triple<String, String?, String?>? = when {
            showingPage -> null
            url != null && failed -> Triple(title ?: "Can't load this page", "${detail ?: "error"}. Retrying…", null)
            else -> statusView(ctl.client.current)
        }
        if (view == null) {
            statusBox.visibility = View.GONE
            return
        }
        statusBox.visibility = View.VISIBLE
        statusTitle.text = view.first
        statusDetail.text = view.second ?: ""
        statusDetail.visibility = if (view.second.isNullOrEmpty()) View.GONE else View.VISIBLE
        statusCode.text = view.third ?: ""
        statusCode.visibility = if (view.third.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun statusView(s: ClientStatus): Triple<String, String?, String?>? = when (s) {
        is ClientStatus.NoBox -> when {
            ctl.searching -> Triple("Looking for the box…", "Searching this network.", null)
            ctl.found.count { it.url != null } > 1 -> Triple("Several boxes found", "Press BACK and choose one.", null)
            else -> Triple(
                "No box found yet",
                if (ctl.config.kioskLock) "Still looking. Staff: hold the top-left corner for settings."
                else "Still looking. Or press BACK to type the box address.",
                null,
            )
        }
        is ClientStatus.Unreachable -> Triple("Can't reach the box", "${s.box}: ${s.error}. Trying again…", null)
        is ClientStatus.Pairing -> Triple("Pair this screen", "On the box: TVs page → Venuebox apps → type this code.", s.code.chunked(3).joinToString(" "))
        is ClientStatus.Connecting -> Triple("Connecting to the box…", s.error?.let { "${s.box}: $it" } ?: s.box, null)
        is ClientStatus.Replaced -> Triple("Paired elsewhere", "Another copy of this app connected with this device's pairing. Trying again in a few minutes.", null)
        is ClientStatus.Connected -> null // black until the box shows something
    }

    // ---------------------------------------------------------------- settings panel

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // A video playing (panel closed): the remote drives the player; Back stops it.
        if (panel.visibility != View.VISIBLE && video.onKey(event)) return true
        // Kiosk lock: the device's keys don't open the panel (staff hold a corner and type the PIN).
        if (locked() && panel.visibility != View.VISIBLE &&
            (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS)
        ) return true
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS) {
            if (event.action == KeyEvent.ACTION_UP) showPanel(panel.visibility != View.VISIBLE)
            return true
        }
        // Panel closed: OK / centre also opens it (remotes without a menu key). Not in touch mode,
        // where Enter belongs to the page's fields.
        if (panel.visibility != View.VISIBLE && !touchWeb && !locked() && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            if (event.action == KeyEvent.ACTION_UP) showPanel(true)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showPanel(on: Boolean) {
        // Kiosk lock: only the PIN opens the panel (not keys, not "no box found").
        if (on && locked()) return
        panel.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            panel.bringToFront()
            refreshPanel()
            if (ctl.found.isEmpty() && !ctl.searching) ctl.search()
            firstButton.requestFocus()
        } else {
            immersive()
            // Closing the panel locks again (after the PIN, or right after the lock was turned on).
            unlocked = false
            enforceLock()
        }
    }

    // ---------------------------------------------------------------- kiosk lock

    /** Kiosk lock on and not opened with the PIN. */
    private fun locked() = ctl.config.kioskLock && !unlocked

    /** Locked: Venuebox is the home screen and the screen is pinned (lock task); else neither pin. */
    private fun enforceLock() {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val pinned = am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
        if (locked()) {
            if (!home.enabled) home.set(true)
            AdminReceiver.prepareLock(this) // device owner: pinned without asking, home without a chooser
            if (!pinned) {
                try {
                    startLockTask()
                } catch (e: Exception) {
                    Log.w(TAG, "kiosk lock: can't pin the screen (${e.javaClass.simpleName})")
                }
            }
        } else if (pinned) {
            try {
                stopLockTask()
            } catch (_: Exception) {
            }
        }
        corner.visibility = if (locked()) View.VISIBLE else View.GONE
        if (locked()) corner.bringToFront()
    }

    /** Held a corner for 3 s while locked: the PIN opens the settings panel (and unpins). */
    private fun askPin() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Staff: type the PIN")
            .setView(input)
            .setPositiveButton("Unlock") { _, _ ->
                if (checkPin(input.text.toString(), ctl.config.pinHash)) {
                    Log.i(TAG, "kiosk lock: unlocked with the PIN")
                    unlocked = true
                    enforceLock()
                    showPanel(true)
                } else {
                    Log.i(TAG, "kiosk lock: wrong PIN")
                    android.widget.Toast.makeText(this, "Wrong PIN", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCorner() {
        val hold = Runnable { askPin() }
        corner = View(this).apply {
            visibility = View.GONE
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> handler.postDelayed(hold, CORNER_HOLD_MS)
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(hold)
                }
                true
            }
        }
        root.addView(corner, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.TOP or Gravity.START))
    }

    private fun refreshPanel() {
        if (!::panel.isInitialized) return
        val s = ctl.client.current
        panelStatus.text = when (s) {
            is ClientStatus.Connected -> "Connected to ${ctl.config.boxName ?: s.box} as “${s.name}”."
            is ClientStatus.Pairing -> "Waiting for pairing (code on screen)."
            is ClientStatus.Connecting -> "Connecting to ${s.box}${s.error?.let { ": $it" } ?: ""}"
            is ClientStatus.Unreachable -> "Can't reach ${s.box}: ${s.error}"
            is ClientStatus.Replaced -> "Paired elsewhere: retrying later."
            is ClientStatus.NoBox -> "No box set."
        }
        searchButton.text = if (ctl.searching) "Searching…" else "Search again"
        searchButton.isEnabled = !ctl.searching
        foundList.removeAllViews()
        if (ctl.found.isEmpty()) {
            foundList.addView(note(if (ctl.searching) "Searching…" else "None found. (The emulator and some venue networks can't see them: type the address below.)"))
        }
        for (b in ctl.found) {
            val current = b.id == ctl.config.boxId
            val label = "${b.name}${if (current) "  (current)" else ""}${if (b.url == null) "  (no answer)" else ""}"
            foundList.addView(button(label) {
                val err = ctl.useFound(b)
                addressMsg.text = err ?: "Using ${b.name}."
            }.apply { isEnabled = b.url != null })
        }
        if (addressInput.text.isEmpty()) ctl.config.box?.let { addressInput.setText(it.removePrefix("http://")) }
        nameInput.hint = ctl.defaultName()
        if (nameInput.text.isEmpty()) ctl.config.name?.let { nameInput.setText(it) }
        val isHome = !ctl.isTv() && home.enabled && home.isHome
        val canStart = isHome || Settings.canDrawOverlays(this)
        autostartNote.text = when {
            isHome -> "Start at boot: on (Venuebox is the home screen)."
            canStart -> "Start at boot: on." +
                if (ctl.isTv()) "" else "\nA screen lock (PIN, pattern) holds it until someone unlocks: use None or Swipe."
            else -> "Start at boot: needs “Display over other apps” → Grant.\n" +
                "(Or from a computer: adb shell appops set $packageName SYSTEM_ALERT_WINDOW allow)"
        }
        autostartNote.setTextColor(if (canStart) 0xFFB8BCC6.toInt() else Color.WHITE)
        grantButton.visibility = if (canStart) View.GONE else View.VISIBLE

        val touch = wantTouch()
        touchNote.text = when {
            ctl.config.touchMode -> "Always on here: people tap the page; taps stay on the shown page's site, " +
                "and games treat this as a shared screen (they forget the last person)."
            boxTouch -> "On: staff switched Touch on for this screen on the box's TVs page."
            else -> "Off: the box decides. Staff switch Touch on for this screen on the box's TVs page " +
                "(for tablets and touch TVs used as kiosks)."
        }
        touchToggle.text = if (ctl.config.touchMode) "Let the box decide" else "Always on here"

        lockSection.visibility = if (ctl.hasTouch() && !ctl.isTv()) View.VISIBLE else View.GONE
        lockNote.text = if (ctl.config.kioskLock) {
            "On: Venuebox is the home screen and the screen is pinned. To get here, hold the top-left " +
                "corner for 3 seconds and type the PIN. It locks again when this panel closes."
        } else {
            "Off. For kiosk tablets: Venuebox becomes the home screen (it starts at boot) and the screen " +
                "is pinned, so people can't leave it. Staff get out by holding the top-left corner and " +
                "typing a PIN. Set a PIN (4 to 8 digits) to turn it on."
        }
        val owner = AdminReceiver.isOwner(this)
        lockNote.append(
            if (owner) "\nVenuebox is this device's owner: the screen is pinned without asking."
            else "\nAndroid asks once each time it pins (staff tap Got it). For a lock nobody can refuse, " +
                "make Venuebox the device owner on a freshly reset tablet: adb shell dpm set-device-owner " +
                "$packageName/.android.AdminReceiver",
        )
        ownerButton.visibility = if (owner) View.VISIBLE else View.GONE
        pinInput.visibility = if (ctl.config.kioskLock) View.GONE else View.VISIBLE
        lockToggle.text = if (ctl.config.kioskLock) "Turn the lock off" else "Lock with this PIN"
        // The big keyboard is a touch-mode option: for devices whose own keyboard is poor (a TV
        // box with a touch panel gets the full-screen remote keyboard).
        keyboardNote.visibility = if (touch) View.VISIBLE else View.GONE
        keyboardToggle.visibility = keyboardNote.visibility
        keyboardNote.text = if (ctl.config.bigKeyboard) {
            "Typing: the games' big on-screen keyboard."
        } else {
            "Typing: Android's keyboard. Switch to the games' big keyboard if this device's own " +
                "is awkward to tap (e.g. a TV box with a touch panel)."
        }
        keyboardToggle.text = if (ctl.config.bigKeyboard) "Use Android's keyboard" else "Use the big on-screen keyboard"

        // Google TV and most TV sticks don't let another app be the home screen: tablets/phones only.
        homeSection.visibility = if (ctl.isTv()) View.GONE else View.VISIBLE
        homeNote.text = when {
            !home.enabled -> "Off. Turn on to make Venuebox this device's home screen: back after every " +
                "reboot and on the home button, with no other permission."
            !isHome -> "On, but not picked yet: choose Venuebox as the home app (Always)."
            else -> "On: Venuebox is the home screen. Turn off for the normal home screen."
        }
        homeToggle.text = if (home.enabled) "Turn off" else "Turn on"
        homeChoose.visibility = if (home.enabled && !isHome) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- UI building

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val match = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        webHolder = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(webHolder, match)

        statusTitle = text(34f, Typeface.BOLD)
        statusCode = text(96f, Typeface.BOLD).apply {
            setTextColor(AMBER)
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        statusDetail = text(20f).apply { setTextColor(0xFFB8BCC6.toInt()) }
        statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(48), dp(48), dp(48), dp(48))
            addView(statusTitle)
            addView(statusCode)
            addView(statusDetail)
        }
        root.addView(statusBox, match)

        identifyView = text(72f, Typeface.BOLD).apply {
            setBackgroundColor(0xCC000000.toInt())
            setTextColor(AMBER)
            visibility = View.GONE
        }
        root.addView(identifyView, match)

        buildPanel()
        root.addView(panel, FrameLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
        buildCorner()
    }

    private fun buildPanel() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(28), dp(32), dp(28))
        }
        col.addView(text(28f, Typeface.BOLD, Gravity.START).apply { text = "Venuebox" })
        col.addView(note("Version ${BuildConfig.VERSION_NAME}. BACK closes this panel."))
        panelStatus = note("").apply { setTextColor(Color.WHITE); setPadding(0, dp(8), 0, dp(8)) }
        col.addView(panelStatus)

        col.addView(heading("Boxes on this network"))
        foundList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(foundList)
        searchButton = button("Search again") { ctl.search() }
        col.addView(searchButton)

        col.addView(heading("Type the box address"))
        addressInput = EditText(this).apply {
            hint = "192.168.1.20 or 192.168.1.20:7210"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF7A808C.toInt())
        }
        col.addView(addressInput)
        addressMsg = note("")
        val connect = button("Connect") {
            addressMsg.text = "Checking…"
            ctl.setAddress(addressInput.text.toString()) { err ->
                addressMsg.text = err ?: "Connecting to ${BoxAddress.normalize(addressInput.text.toString())}…"
            }
        }
        addressInput.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_GO) connect.performClick()
            id == EditorInfo.IME_ACTION_GO
        }
        col.addView(connect)
        col.addView(addressMsg)

        col.addView(heading("This device's name"))
        nameInput = EditText(this).apply {
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF7A808C.toInt())
        }
        col.addView(nameInput)
        col.addView(note("Used when pairing. Staff can rename it on the box's TVs page."))
        col.addView(button("Save name") { ctl.setName(nameInput.text.toString()); addressMsg.text = "Name saved." })

        col.addView(heading("Start after a power cut"))
        autostartNote = note("")
        col.addView(autostartNote)
        grantButton = button("Grant") {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                addressMsg.text = "This TV has no settings page for it: adb shell appops set $packageName SYSTEM_ALERT_WINDOW allow"
            }
        }
        col.addView(grantButton)

        col.addView(heading("Touch mode"))
        touchNote = note("")
        col.addView(touchNote)
        touchToggle = button("Always on here") {
            ctl.config.touchMode = !ctl.config.touchMode
            Log.i(TAG, "touch mode ${if (ctl.config.touchMode) "always on" else "from the box"}")
            if (wantTouch() != touchWeb) rebuildWeb()
            refreshPanel()
        }
        col.addView(touchToggle)
        keyboardNote = note("")
        col.addView(keyboardNote)
        keyboardToggle = button("Use the big on-screen keyboard") {
            ctl.config.bigKeyboard = !ctl.config.bigKeyboard
            Log.i(TAG, "big keyboard ${if (ctl.config.bigKeyboard) "on" else "off"}")
            rebuildWeb()
            refreshPanel()
        }
        col.addView(keyboardToggle)

        homeSection =LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        homeSection.addView(heading("Home screen (dedicated tablets)"))
        homeNote = note("")
        homeSection.addView(homeNote)
        homeToggle = button("Turn on") {
            val on = !home.enabled
            home.set(on)
            if (on) home.choose(this)
            addressMsg.text = if (on) "Home-screen mode on: pick Venuebox as the home app." else "Home-screen mode off."
            refreshPanel()
        }
        homeSection.addView(homeToggle)
        homeChoose = button("Choose the home app") { home.choose(this) }
        homeSection.addView(homeChoose)
        col.addView(homeSection)

        lockSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lockSection.addView(heading("Kiosk lock (touch tablets)"))
        lockNote = note("")
        lockSection.addView(lockNote)
        pinInput = EditText(this).apply {
            hint = "PIN (4 to 8 digits)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF7A808C.toInt())
        }
        lockSection.addView(pinInput)
        lockToggle = button("Lock with this PIN") {
            if (ctl.config.kioskLock) {
                ctl.config.kioskLock = false
                Log.i(TAG, "kiosk lock off")
                AdminReceiver.releaseLock(this)
                enforceLock()
                addressMsg.text = "Kiosk lock off. (Home-screen mode stays as set above.)"
            } else {
                val pin = pinInput.text.toString()
                if (!validPin(pin)) {
                    addressMsg.text = "The PIN must be 4 to 8 digits."
                } else {
                    ctl.config.pinHash = hashPin(pin)
                    ctl.config.kioskLock = true
                    pinInput.setText("")
                    Log.i(TAG, "kiosk lock on")
                    if (!home.enabled) home.set(true)
                    AdminReceiver.prepareLock(this) // device owner: home without the chooser
                    addressMsg.text = "Kiosk lock on. It locks when this panel closes."
                    if (!home.isHome) home.choose(this)
                }
            }
            refreshPanel()
        }
        lockSection.addView(lockToggle)
        ownerButton = button("Stop being the device owner") {
            AdminReceiver.giveUpOwner(this)
            addressMsg.text = "Venuebox is no longer the device owner."
            refreshPanel()
        }
        lockSection.addView(ownerButton)
        col.addView(lockSection)

        col.addView(heading("Pairing"))
        col.addView(button("Unpair (show a new code)") { ctl.unpair(); addressMsg.text = "Unpaired." })
        firstButton = button("Close") { showPanel(false) }
        col.addView(firstButton)

        panel = ScrollView(this).apply {
            background = GradientDrawable().apply { setColor(0xF0111318.toInt()) }
            addView(col)
            visibility = View.GONE
            isFillViewport = true
        }
    }

    private fun text(sp: Float, style: Int = Typeface.NORMAL, gravity: Int = Gravity.CENTER) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(Color.WHITE)
        setTypeface(typeface, style)
        this.gravity = gravity
    }

    private fun heading(s: String) = text(18f, Typeface.BOLD, Gravity.START).apply {
        text = s
        setTextColor(AMBER)
        setPadding(0, dp(20), 0, dp(6))
    }

    private fun note(s: String) = text(15f, gravity = Gravity.START).apply {
        text = s
        setTextColor(0xFFB8BCC6.toInt())
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    private companion object {
        const val AMBER = 0xFFF5A82B.toInt()
        const val MAX_PREVIEW_B64 = 270_000 // ≈200 KB of JPEG
        const val CSS_WIDTH = 1920
        /** Kiosk lock: hold the top-left corner this long for the PIN prompt. */
        const val CORNER_HOLD_MS = 3000L
        /** Touch mode: "many people use this screen" (GameKit 0.10.2), so games forget the last person. */
        const val SHARED_SCREEN_JS = "window.__BARGAMES_SHARED_SCREEN__ = true;"
        /**
         * Touch mode + big keyboard: GameKit 0.10's <OnScreenKeyboard /> shows its big keys. Its
         * fields are inputmode=none; focusing one also puts away Android's keyboard if a plain
         * field had brought it up (Chromium keeps it showing otherwise).
         */
        const val KEYBOARD_JS = "window.__BARGAMES_KEYBOARD__ = true;" +
            "document.addEventListener('focusin',function(e){var t=e.target;" +
            "if(t&&t.inputMode==='none'&&window.VenueboxTouch)VenueboxTouch.hideKeyboard();},true);"
        val WEB_SCHEMES = setOf("http", "https", "data", "about", "javascript")
        const val METRICS_JS =
            "JSON.stringify({innerWidth:innerWidth,innerHeight:innerHeight,dpr:devicePixelRatio," +
                "scale:window.visualViewport?visualViewport.scale:null,keyboardFlag:window.__BARGAMES_KEYBOARD__===true," +
                "sharedFlag:window.__BARGAMES_SHARED_SCREEN__===true," +
                "meta:[].map.call(document.querySelectorAll('meta[name=viewport]'),function(m){return m.content})})"
        const val HIDE_CURSOR_JS =
            "(function(){var s=document.createElement('style');s.textContent='*,*::before,*::after{cursor:none!important}';(document.head||document.documentElement).appendChild(s);})()"
    }
}
