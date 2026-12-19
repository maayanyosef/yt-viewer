package local.youtubetv.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * The WebView, and the only thing in the app that talks to it.
 *
 * It owns the page, the JavaScript bridge and the four commands the player understands. It
 * holds **no rule at all**: everything it learns goes straight to [onEvent] as a
 * [PlayerEvent], and everything it is told to do comes from the Activity's key handling. That
 * is what leaves the rules in `PlaybackRules.kt` and `PlaybackSession.kt`, where they are
 * testable with no device.
 *
 * @param onEvent called on the main thread, because the bridge is called on a WebView thread
 *   of its own and everything downstream of it touches Compose state.
 * @param quality the cap on the picture YouTube may pick. Read once, when the page is built,
 *   so a change on the menu applies from the next play.
 * @param onRendererGone called on the main thread when Android killed the page's renderer to
 *   free memory, or it crashed. The page is dead from then on and has to be thrown away.
 */
class PlayerController(
    context: Context,
    private val language: String = PLAYER_LANGUAGE,
    private val quality: VideoQuality = VideoQuality.AUTO,
    private val onEvent: (PlayerEvent) -> Unit,
    private val log: (String) -> Unit = {},
    private val onRendererGone: () -> Unit = {},
) {

    /**
     * The player's size for [quality], from the screen's own measurements.
     *
     * The WebView's `devicePixelRatio` is the display density, and its viewport is the
     * screen in dp, because the player is drawn full screen.
     */
    private val cappedSize: Pair<Int, Int>? = context.resources.displayMetrics.let { metrics ->
        cappedPlayerSize(
            maxHeight = quality.maxHeight,
            devicePixelRatio = metrics.density.toDouble(),
            viewportHeight = Math.round(metrics.heightPixels / metrics.density),
        )
    }

    /** What the household is waiting to see, held until the player says it is ready. */
    private var pending: Load? = null

    private var ready = false

    /**
     * Which load the page is on, counted from one.
     *
     * One controller now shows a whole chain of videos, because autoplay-next has to replace
     * the related-video wall before it is seen and so cannot build a new page. That leaves
     * one page reporting for two videos at the handover: the finished video's last ticks are
     * still queued on the WebView's thread while the next video is loading.
     *
     * Every event the page sends carries the load it belongs to, and an event naming a load
     * this controller has moved on from is dropped here. Without it a tick left over from a
     * forty minute video would be written into the log as the position of the video that
     * replaced it, and a position past the completion threshold would mark it watched.
     */
    private var generation = 0

    @SuppressLint("SetJavaScriptEnabled")
    val view: WebView = WebView(context).apply {
        // The WebView must never hold focus. Chromium turns spatial navigation on at the
        // first D-pad key and starts moving a focus ring around YouTube's own chrome. Every
        // key is taken by the Activity instead. Spec section 8.1.
        isFocusable = false
        isFocusableInTouchMode = false
        setBackgroundColor(Color.BLACK)

        // Without explicit LayoutParams the WebView is measured as wrap-content inside a
        // Compose AndroidView. A wrap-content WebView reports a zero-height viewport, so the
        // player iframe is 0 tall, MediaCodec drops every frame and the television shows a
        // black screen with working audio. Found on the TCL, 2026-09-19. Spec section 8.1.
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )

        settings.javaScriptEnabled = true
        // YouTube's player writes to localStorage.
        settings.domStorageEnabled = true
        // The default is true, which would block autoplay with no pointer on the screen.
        settings.mediaPlaybackRequiresUserGesture = false

        // A television with little memory is where Android kills a renderer first. Asking for
        // `IMPORTANT`, and keeping it while the app is in the background is not asked for,
        // makes the player's renderer one of the last things freed while it is on screen.
        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)

        webViewClient = object : WebViewClient() {
            // Without this override a killed renderer takes the whole app down with it, which
            // on the television reads as the video freezing and the app vanishing. Answering
            // true keeps the app alive. The WebView is unusable after this, so it is handed
            // back to the Activity to throw away.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                log(
                    "The player's renderer is gone: " +
                        if (detail.didCrash()) "it crashed." else "Android freed it for memory.",
                )
                view.post { onRendererGone() }
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                // Kept, and quiet. The player is the one part of this app whose failures are
                // invisible otherwise, and a console line is often the only sign of one.
                log("player console: ${message.message()}")
                return true
            }
        }
        addJavascriptInterface(Bridge(), PlayerHtml.BRIDGE)

        // YouTube's player writes `yt-player-performance-cap` to its own localStorage when it
        // sees frames dropped, and from then on holds every video under that cap, with no
        // expiry the household can reach. On the Mi TV it held every video at `medium`
        // (360p) for three weeks. Deleting it before every load put the same video on
        // `hd1080` at once. Measured from the app's log, 2026-12-19. The player frame is
        // youtube.com, so only a document-start script reaches its storage.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(this, YOUTUBE_FRAME_SCRIPT, YOUTUBE_FRAME_ORIGINS)
        } else {
            log("This WebView cannot run a document-start script, so YouTube's performance cap stays.")
        }

        log("Player page built with video quality ${quality.label}, player size ${cappedSize ?: "full screen"}.")

        // loadDataWithBaseURL, never loadData: the base URL becomes window.origin and is sent
        // as the Referer for the player iframe. Without it the player answers error 153.
        loadDataWithBaseURL(
            PlayerHtml.BASE_URL,
            PlayerHtml.build(hl = language, cappedSize = cappedSize),
            "text/html",
            "UTF-8",
            null,
        )
    }

    private inner class Bridge {
        @JavascriptInterface
        fun event(json: String) {
            val envelope = parsePlayerEventEnvelope(json) ?: return
            view.post {
                val event = envelope.event
                if (event is PlayerEvent.Ready) {
                    ready = true
                    pending?.let { load ->
                        pending = null
                        sendLoad(load)
                    }
                }
                // Generation 0 is everything the page says that belongs to no load at all:
                // it is ready, the IFrame script failed, a script threw. Those always pass.
                if (envelope.generation != 0 && envelope.generation != generation) return@post
                onEvent(event)
            }
        }
    }

    /**
     * Shows a video, from [startSeconds].
     *
     * Asked for before the page is ready, it is remembered and sent the moment it is. The
     * household presses the centre button well before the IFrame API script has downloaded,
     * and losing that press would look like a dead remote.
     *
     * **The same controller loads every video of a chain.** Autoplay-next has to replace the
     * related-video wall before the household sees it, and a new page takes about two
     * seconds to build a player, so there is no time to make one. Spec sections 8.6 and 8.7.
     *
     * @param pauseOnStart stops the video on its first frame, which is what the five second
     *   countdown of spec section 8.6 plays behind. [play] is what ends it.
     */
    fun load(
        videoId: String,
        startSeconds: Int,
        durationSeconds: Int?,
        pauseOnStart: Boolean = false,
        rate: Float = 1f,
    ) {
        // Bumped here and not in `sendLoad`, so that a load asked for before the page is
        // ready already owns its number and every event of the load before it is stale from
        // this moment on.
        generation += 1
        val load = Load(videoId, startSeconds, durationSeconds, pauseOnStart, generation, rate)
        if (!ready) {
            pending = load
            return
        }
        sendLoad(load)
    }

    private fun sendLoad(load: Load) {
        // The id comes from the Data API and is always letters, digits, dash and underscore.
        // It is still quoted through JSONObject.quote, because a value from the network that
        // is pasted into JavaScript is exactly the shape of mistake that is worth not making.
        //
        // The duration is the Data API's, and the page uses it only to stop a seek landing
        // past the end. The player's own `getDuration` is never used, because an in-stream ad
        // makes it report the ad's length.
        js(
            "ytLoad(${org.json.JSONObject.quote(load.videoId)}, " +
                "${load.startSeconds}, ${load.durationSeconds ?: 0}, " +
                "${load.generation}, ${load.pauseOnStart}, ${load.rate});",
        )
    }

    /** What to show, held until the page is ready for it. */
    private data class Load(
        val videoId: String,
        val startSeconds: Int,
        val durationSeconds: Int?,
        val pauseOnStart: Boolean,
        val generation: Int,
        /** The Source's speed. Fork 0.5. */
        val rate: Float,
    )

    /**
     * The app is going into the background, so the video stops and the page goes to sleep.
     *
     * Without this, pressing `HOME` left the video playing: the Google TV launcher came up
     * with the household still listening to it, and nothing stopped until Android happened to
     * kill the Activity. `WebView.onPause` also stops the page's own timers, so the position
     * is not polled against a video nobody is watching.
     *
     * Coming back does **not** start it again. The household left; a paused video with its
     * position on screen is what they should find.
     */
    fun pauseForBackground() {
        // Straight to the WebView, not through `js`, which posts. `Activity.onPause` already
        // runs on the main thread, and a posted command would land after `view.onPause()` had
        // stopped the page, which is exactly when it would be dropped and the audio would
        // carry on.
        runCatching { view.evaluateJavascript("ytPause();", null) }
        view.onPause()
        view.pauseTimers()
    }

    /** The app is on screen again. The page wakes, and the video stays paused. */
    fun resumeFromBackground() {
        view.onResume()
        view.resumeTimers()
    }

    fun togglePlay() = js("ytTogglePlay();")

    fun play() = js("ytPlay();")

    fun pause() = js("ytPause();")

    fun seekBy(deltaSeconds: Int) = js("ytSeekBy($deltaSeconds);")

    /** The speed, at once. One of `PlaybackSettings.RATES`. */
    fun setRate(rate: Float) = js("ytSetRate($rate);")

    private fun js(code: String) {
        view.post { view.evaluateJavascript(code, null) }
    }

    /**
     * Stops the video and throws the WebView away.
     *
     * `loadUrl("about:blank")` first, because destroying a WebView that is still playing can
     * leave the audio running for a second or two after the household is back on the grid.
     */
    fun destroy() {
        runCatching {
            view.loadUrl("about:blank")
            view.removeJavascriptInterface(PlayerHtml.BRIDGE)
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
    }
}

/** The frames the script runs in: YouTube's player, and nothing else. */
private val YOUTUBE_FRAME_ORIGINS = setOf("https://www.youtube.com", "https://www.youtube-nocookie.com")

/**
 * Runs in the player frame before YouTube's own code. It deletes the performance cap and says
 * so in the log, through the console, which the WebView hands to `onConsoleMessage`.
 */
private val YOUTUBE_FRAME_SCRIPT = """
try {
  if (window.top !== window && localStorage.getItem('yt-player-performance-cap') !== null) {
    localStorage.removeItem('yt-player-performance-cap');
    console.log("YouTube's performance cap was removed.");
  }
} catch (e) {}
""".trimIndent()
