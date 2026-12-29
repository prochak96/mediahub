@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.prochak.mediahub

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

/** Plays one link and reports which formats and decoders are really in use. */
class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var info: TextView
    private var videoDecoder = "-"
    private var audioDecoder = "-"
    private var audioOutput = "-"
    private var error: String? = null
    private var position = 0L
    private lateinit var extras: PlayerExtras
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            player?.let { extras.tick(it) }
            handler.postDelayed(this, 500)
        }
    }

    companion object {
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_REMEMBER = "remember"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = PlayerView(this).apply { setShowSubtitleButton(true) }
        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xC0000000.toInt())
            textSize = 14f
            setPadding(24, 16, 24, 16)
        }
        info.visibility = View.GONE
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view)
            addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        }
        setContentView(root)
        extras = PlayerExtras(this, view, root)
    }

    override fun onStart() {
        super.onStart()
        val uri = intent.data ?: return finish()
        // only links typed in by hand are listed again
        if (intent.getBooleanExtra(EXTRA_REMEMBER, true)) RecentLinks.add(this, uri.toString())
        error = null

        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("MediaHub/0.1")
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
        // the device's own decoders and passthrough come first; FFmpeg only fills gaps
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers).setMediaSourceFactory(sources).build().also { p ->
            // start on the title's original language when the file has it
            intent.getStringExtra(EXTRA_LANGUAGE)?.let {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setPreferredAudioLanguage(it).build()
            }
            view.player = p
            p.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime, decoderName: String,
                    initializedTimestampMs: Long, initializationDurationMs: Long,
                ) { videoDecoder = decoderName; refresh() }

                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime, decoderName: String,
                    initializedTimestampMs: Long, initializationDurationMs: Long,
                ) { audioDecoder = decoderName; refresh() }

                override fun onAudioTrackInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig,
                ) {
                    val pcm = audioTrackConfig.encoding == C.ENCODING_PCM_16BIT ||
                        audioTrackConfig.encoding == C.ENCODING_PCM_FLOAT
                    audioOutput = if (pcm) "decoded to PCM" else "passthrough (encoding ${audioTrackConfig.encoding})"
                    refresh()
                }

                override fun onVideoInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime, format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) = refresh()
            })
            p.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) = refresh()
                override fun onPlayerError(e: PlaybackException) {
                    // the code name only: messages can include the link
                    error = e.errorCodeName
                    info.visibility = View.VISIBLE
                    refresh()
                }
            })
            p.setMediaItem(MediaItem.fromUri(uri), position)
            p.playWhenReady = true
            p.prepare()
        }
        refresh()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
        player?.let { position = it.currentPosition; it.release() }
        player = null
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        position = 0
        extras.reset()
    }

    /** Up or Menu shows and hides the format panel; other keys drive the player. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val toggles = event.keyCode == KeyEvent.KEYCODE_MENU ||
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && !view.isControllerFullyVisible)
        if (toggles) {
            if (event.action == KeyEvent.ACTION_UP) {
                info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            // Back closes a card or button before it leaves the player
            if (event.action == KeyEvent.ACTION_UP && extras.dismiss()) return true
            return super.dispatchKeyEvent(event)
        }
        if (extras.down(event)) return true
        if (extras.handles(event)) return super.dispatchKeyEvent(event)
        if (view.dispatchKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun refresh() {
        val p = player ?: return
        val video = p.videoFormat
        val audio = p.audioFormat
        info.text = buildString {
            appendLine("VIDEO  " + (video?.let {
                "${it.width}x${it.height}  ${it.sampleMimeType}  ${it.codecs ?: ""}"
            } ?: "-"))
            appendLine("Range: " + range(video))
            appendLine("Decoder: $videoDecoder")
            val name = videoDecoder.lowercase()
            if (range(video).startsWith("Dolby Vision") && videoDecoder != "-" &&
                listOf("dv", "dolby").none { it in name }
            ) appendLine("Note: no Dolby Vision decoder in use, showing the base layer only")
            appendLine("AUDIO  " + (audio?.let {
                "${it.sampleMimeType}  ${it.channelCount} ch  ${it.language ?: ""}"
            } ?: "-"))
            appendLine("Audio decoder: $audioDecoder    Output: $audioOutput")
            appendLine("Screen supports: " + screenHdr())
            unsupported(p.currentTracks).takeIf { it.isNotEmpty() }?.let { appendLine("Cannot play: $it") }
            error?.let { appendLine("ERROR: $it") }
            append("Press Up to hide or show this")
        }
    }

    private fun range(f: Format?): String {
        if (f == null) return "-"
        val codecs = f.codecs ?: ""
        if (f.sampleMimeType == "video/dolby-vision" || codecs.startsWith("dv")) {
            val profile = codecs.split('.').getOrNull(1) ?: "?"
            return "Dolby Vision, profile $profile"
        }
        return when (f.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 / HDR10+ (PQ)"
            C.COLOR_TRANSFER_HLG -> "HLG"
            null -> "not stated"
            else -> "SDR"
        }
    }

    private fun screenHdr(): String {
        @Suppress("DEPRECATION")
        val types = windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes ?: intArrayOf()
        return types.joinToString {
            when (it) {
                Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
                Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                else -> "type $it"
            }
        }.ifEmpty { "SDR only" }
    }

    /** Video and audio types in the file that the TV reports it cannot play. */
    private fun unsupported(tracks: Tracks): String = tracks.groups
        .filter { (it.type == C.TRACK_TYPE_VIDEO || it.type == C.TRACK_TYPE_AUDIO) && !it.isSupported }
        .mapNotNull { it.getTrackFormat(0).sampleMimeType }
        .distinct().joinToString()
}
