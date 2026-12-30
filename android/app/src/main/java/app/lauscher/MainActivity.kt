package app.lauscher

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.webkit.WebViewAssetLoader
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject

/** Zeigt die Web-Oberfläche und verbindet sie mit dem PlaybackService. */
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var future: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var status = "{}"
    private var errors = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val light = resources.getBoolean(R.bool.light)
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
        web = WebView(this); web.setBackgroundColor(getColor(R.color.bg))
        val root = FrameLayout(this).apply { addView(web) }; setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, i ->
            val s = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(s.left, s.top, s.right, s.bottom); WindowInsetsCompat.CONSUMED
        }
        web.settings.javaScriptEnabled = true; web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false; web.settings.allowContentAccess = false
        val assets = WebViewAssetLoader.Builder().addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = assets.shouldInterceptRequest(r.url)
            // Die Brücke darf nur die eigene Oberfläche sehen; alles andere geht in den Browser.
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.host == HOST) return false
                if (r.url.scheme == "https") runCatching { startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "LauscherNative")
        if (b == null || web.restoreState(b) == null) web.loadUrl("https://$HOST/web/index.html")
        onBackPressedDispatcher.addCallback(this) {
            web.evaluateJavascript("androidBack()") { if (it != "true") if (web.canGoBack()) web.goBack() else moveTaskToBack(true) }
        }
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); web.saveState(o) }

    override fun onStart() {
        super.onStart(); web.onResume()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync(); future = f
        f.addListener({
            if (future !== f || f.isCancelled) return@addListener
            player = runCatching { f.get() }.getOrNull()?.also { it.addListener(listener) }; main.post(tick)
        }, mainExecutor)
    }
    override fun onStop() {
        main.removeCallbacks(tick); player = null; future?.let { MediaController.releaseFuture(it) }; future = null; web.onPause(); super.onStop()
    }
    override fun onDestroy() { web.destroy(); super.onDestroy() }

    private val listener = object : Player.Listener {
        override fun onPlayerError(e: androidx.media3.common.PlaybackException) { errors++; publish() }
        override fun onEvents(p: Player, e: Player.Events) = publish()
    }
    private val tick = object : Runnable { override fun run() { publish(); main.postDelayed(this, 250) } }
    private fun publish() {
        val p = player ?: return; val s = PlaybackService.instance
        status = JSONObject().put("rev", Store.rev).put("key", p.currentMediaItem?.mediaId?.removePrefix("ep:") ?: JSONObject.NULL)
            .put("t", p.currentPosition / 1000.0).put("d", if (p.duration > 0) p.duration / 1000.0 else 0.0)
            .put("ready", p.playbackState != Player.STATE_IDLE && p.duration > 0)
            .put("on", p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playbackState != Player.STATE_IDLE)
            .put("wait", p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
            .put("errors", errors).put("sleep", s != null && (s.sleepAt > 0 || s.sleepEnd)).toString()
    }

    /** Läuft auf einem Hintergrund-Thread der WebView, der Player gehört dem Haupt-Thread. */
    private inner class Bridge {
        private fun run(f: (MediaController) -> Unit) { main.post { player?.let { f(it); publish() } } }
        @JavascriptInterface fun state() = Store.json()
        @JavascriptInterface fun status() = status
        @JavascriptInterface fun edit(patch: String) = Store.edit(JSONObject(patch))
        @JavascriptInterface fun play(ep: String) {
            val e = Ep(JSONObject(ep)); Store.remember(listOf(e))
            run { it.setMediaItem(MediaItem.Builder().setMediaId("ep:" + e.key).build()); it.prepare(); it.play() }
        }
        @JavascriptInterface fun resume() = run {
            if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition()
            if (it.playbackState == Player.STATE_IDLE) it.prepare()
            it.play()
        }
        @JavascriptInterface fun pause() = run { it.pause() }
        @JavascriptInterface fun seek(t: Double) = run { it.seekTo((t.coerceAtLeast(0.0) * 1000).toLong()) }
        @JavascriptInterface fun sleep(seconds: Int) = run { PlaybackService.instance?.setSleep(seconds) }
    }
    private companion object { const val HOST = "appassets.androidplatform.net" }
}
