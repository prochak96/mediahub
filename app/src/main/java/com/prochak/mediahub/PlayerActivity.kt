@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.prochak.mediahub

import android.app.Activity
import android.content.pm.ActivityInfo
import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/** Plays one link, with its own controls, and can report which formats and decoders are in use. */
class PlayerActivity : Activity(), PlayerActions {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var info: TextView
    private var videoDecoder = "-"
    private var audioDecoder = "-"
    private var audioOutput = "-"
    private var error: String? = null
    private var networkRetries = 0
    /** True only when the last player error was caused by a network failure. */
    private var networkFailed = false
    /** Set only after a real loss, so unrelated network callbacks cannot restart playback. */
    private var waitingForNetwork = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private lateinit var connectionPanel: LinearLayout
    private lateinit var connectionText: TextView
    private lateinit var retryButton: TextView
    private var position = 0L
    private lateinit var extras: PlayerExtras
    private lateinit var controls: PlayerControls
    private var ticks = 0
    private var awaitingStartChoice = false
    private lateinit var cast: XRayPanel
    /** The video and everything over it, which makes room for X-Ray. */
    private lateinit var stage: FrameLayout
    /** Subtitles are chosen once for each file, when its tracks are known. */
    private var subtitlesChosen = false
    private var subtitleJob = 0
    private var downloaded: SubtitleChoice? = null
    private val tried = HashSet<Long>()
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            player?.let {
                extras.tick(it)
                draw()
                // keep the place now and then, in case the app is closed abruptly
                if (++ticks % 20 == 0 && !awaitingStartChoice) remember()
            }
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
        view = PlayerView(this).apply {
            useController = false
            isFocusable = true
            isFocusableInTouchMode = false
        }
        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xC0000000.toInt())
            textSize = 14f
            setPadding(24, 16, 24, 16)
        }
        info.visibility = View.GONE
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        stage = FrameLayout(this).apply { addView(view) }
        root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        connectionPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(24, 18, 24, 18); background = Ui.shape(this@PlayerActivity, 0xE6222732.toInt(), 14)
            visibility = View.GONE
        }
        connectionText = Ui.text(this, "Connection interrupted", 14f, Color.WHITE, bold = true)
        retryButton = Ui.pill(this, "Retry now", primary = true) { retryPlayback() }
        connectionPanel.addView(connectionText)
        connectionPanel.addView(Ui.space(this, retryButton, top = 10))
        root.addView(connectionPanel, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dp(this@PlayerActivity, 28) })
        controls = PlayerControls(this, this)
        stage.addView(controls)
        setContentView(root)
        extras = PlayerExtras(this, view, stage, controls, { remember() }) { startNext() }
        cast = XRayPanel(this) { closeCast() }
        root.addView(cast)
        stage.addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        view.setOnClickListener { controls.show() }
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
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        networkFailed = false
                        waitingForNetwork = false
                        connectionPanel.visibility = View.GONE
                        updateStablePlaybackTimer(p, p.isPlaying)
                    } else {
                        updateStablePlaybackTimer(p, false)
                    }
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateStablePlaybackTimer(p, isPlaying)
                }
                override fun onTracksChanged(tracks: Tracks) {
                    chooseSubtitles(tracks)
                    refresh()
                }
                override fun onPlayerError(e: PlaybackException) {
                    error = e.errorCodeName
                    val code = e.errorCodeName.uppercase()
                    val networkFailure = code.contains("NETWORK") || code.contains("TIMEOUT") || code.contains("CONNECTION") ||
                        generateSequence(e as Throwable?) { it.cause }.any {
                            it is java.net.UnknownHostException || it is java.net.SocketException ||
                                it is java.net.SocketTimeoutException || it is java.net.ConnectException
                        }
                    updateStablePlaybackTimer(p, false)
                    networkFailed = networkFailure
                    waitingForNetwork = networkFailure && !hasValidatedNetwork()
                    connectionPanel.visibility = View.VISIBLE
                    retryButton.visibility = View.VISIBLE
                    connectionText.text = when {
                        waitingForNetwork -> "Internet connection lost. Waiting for connection…"
                        networkFailure && networkRetries < 3 -> "Connection interrupted. Retrying…"
                        networkFailure -> "Couldn't reconnect after several attempts."
                        code.contains("DECOD") || code.contains("RENDER") -> "This video format could not be played by this device."
                        code.contains("BAD_HTTP_STATUS") || code.contains("FILE_NOT_FOUND") -> "This stream is unavailable or has expired. Try another source."
                        else -> "Playback failed. You can retry or choose another stream."
                    }
                    if (networkFailure && !waitingForNetwork && networkRetries < 3) {
                        networkRetries++
                        retryButton.visibility = View.GONE
                        handler.postDelayed({
                            if (player === p && p.playbackState == Player.STATE_IDLE) {
                                p.prepare()
                                p.playWhenReady = true
                            }
                        }, 1500L * networkRetries)
                    }
                    refresh()
                }
            })
            // Ask before resuming a previously started film or episode. Keep the
            // player paused at zero until the choice is made, so an accidental Back
            // cannot overwrite the saved position.
            val saved = if (position == 0L && titleId != 0)
                Library.progress(this, intent.title().copy(tv = season >= 0), season, episode)
                    ?.takeIf { it.started } else null
            val resumeAt = saved?.position ?: position
            val ask = saved != null
            p.setMediaItem(mediaItem(), if (ask) 0L else position)
            p.prepare()
            if (ask) {
                awaitingStartChoice = true
                AlertDialog.Builder(this)
                    .setTitle(intent.title().name)
                    .setMessage("You watched ${(saved!!.progress * 100).toInt()}% of this ${if (season >= 0) "episode" else "movie"}.")
                    .setPositiveButton("Resume") { _, _ ->
                        awaitingStartChoice = false
                        position = resumeAt
                        p.seekTo(resumeAt)
                        p.playWhenReady = true
                        controls.show()
                    }
                    .setNegativeButton("Play from beginning") { _, _ ->
                        awaitingStartChoice = false
                        position = 0L
                        p.seekTo(0L)
                        p.playWhenReady = true
                        controls.show()
                    }
                    .setOnCancelListener { finish() }
                    .show()
            } else {
                awaitingStartChoice = false
                p.playWhenReady = true
            }
        }
        refresh()
        registerNetworkCallback()
        handler.post(ticker)
        names()
        controls.show()
    }

    override fun onStop() {
        super.onStop()
        subtitleJob++
        handler.removeCallbacks(ticker)
        stablePlaybackReset?.let(handler::removeCallbacks)
        stablePlaybackReset = null
        unregisterNetworkCallback()
        // left open, it would still be there over a restarted player
        hideCast()
        remember()
        player?.let { position = it.currentPosition; it.release() }
        player = null
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        remember()
        hideCast()
        setIntent(intent)
        position = 0
        extras.reset()
    }

    private fun registerNetworkCallback() {
        if (Build.VERSION.SDK_INT < 24 || networkCallback != null) return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    runOnUiThread { networkRestored() }
                }
            }
            override fun onLost(network: Network) {
                runOnUiThread { networkLost() }
            }
        }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onFailure { networkCallback = null }
    }

    private fun unregisterNetworkCallback() {
        val callback = networkCallback ?: return
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { cm.unregisterNetworkCallback(callback) }
        networkCallback = null
    }

    private fun networkLost() {
        val p = player ?: return
        // Do not replace a decoder, HTTP-status, or other non-network error message.
        if (hasValidatedNetwork() || (p.playerError != null && !networkFailed)) return
        waitingForNetwork = true
        connectionText.text = "Internet connection lost. Waiting for connection…"
        connectionPanel.visibility = View.VISIBLE
        retryButton.visibility = View.VISIBLE
    }

    /** Only a return after a recorded loss may trigger this automatic reconnect. */
    private fun networkRestored() {
        val p = player ?: return
        if (!waitingForNetwork) return
        waitingForNetwork = false
        // Buffered playback may have continued throughout the outage.
        if (p.playbackState == Player.STATE_IDLE) {
            retryPlayback()
        } else {
            connectionPanel.visibility = View.GONE
            retryButton.visibility = View.VISIBLE
        }
    }

    /**
     * Give the automatic retry budget back after 60 seconds of uninterrupted playback.
     * A brief READY/buffering transition does not reset it; playback must remain active.
     */
    private var stablePlaybackReset: Runnable? = null

    private fun updateStablePlaybackTimer(p: ExoPlayer, playing: Boolean) {
        stablePlaybackReset?.let(handler::removeCallbacks)
        stablePlaybackReset = null
        if (!playing || p.playbackState != Player.STATE_READY) return
        val reset = Runnable {
            if (player === p && p.isPlaying && p.playbackState == Player.STATE_READY) {
                networkRetries = 0
            }
            stablePlaybackReset = null
        }
        stablePlaybackReset = reset
        handler.postDelayed(reset, 60_000L)
    }

    private fun retryPlayback() {
        val p = player ?: return
        waitingForNetwork = false
        retryButton.visibility = View.GONE
        connectionText.text = "Reconnecting to stream…"
        connectionPanel.visibility = View.VISIBLE
        networkRetries = 0
        p.prepare()
        p.playWhenReady = true
    }

    private fun hasValidatedNetwork(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private val titleId get() = intent.getIntExtra("id", 0)
    private val season get() = intent.getIntExtra("season", -1)
    private val episode get() = intent.getIntExtra("episode", -1)

    private fun names() {
        val known = titleId != 0
        val title = if (known) intent.title().name else intent.data?.lastPathSegment ?: "Video"
        val detail = if (season >= 0) "S%02dE%02d · %s".format(season, episode, intent.getStringExtra("episodeName") ?: "")
        else intent.title().year
        controls.names(title, detail, episode >= 0, known)
    }

    /** The next episode, in the same player. */
    private fun startNext() {
        val p = player ?: return
        val saved = Library.progress(this, intent.title().copy(tv = true), season, episode)
        position = saved?.takeIf { it.started }?.position ?: 0
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        p.setMediaItem(mediaItem(), position)
        p.prepare()
        p.playWhenReady = true
        names()
        // the panel follows on to the new episode
        if (cast.isOpen) cast.open(true, titleId, season, episode)
    }

    // ------------------------------------------------------------- subtitles

    private val videoName get() = intent.getStringExtra("file") ?: intent.data?.lastPathSegment ?: ""

    private val subtitleKey get() =
        if (titleId != 0) "$titleId:$season:$episode" else "file:$videoName"

    /** The file being played, with any subtitles downloaded for it before. */
    private fun mediaItem(): MediaItem {
        subtitleJob++
        subtitlesChosen = false
        tried.clear()
        val saved = SubtitleMemory.get(this, subtitleKey)
        // timing only holds for the release the subtitles were fetched for
        downloaded = saved?.takeIf { it.path != null && it.video == videoName && java.io.File(it.path).exists() }
        return build()
    }

    private fun build(): MediaItem {
        val item = MediaItem.Builder().setUri(intent.data)
        downloaded?.let { d ->
            item.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(java.io.File(d.path!!)))
                        .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                        .setLanguage(d.language)
                        .setLabel(Subtitles.LABEL + " " + Subtitles.languageName(d.language))
                        .build(),
                ),
            )
        }
        return item.build()
    }

    private fun describe(track: Pair<Tracks.Group, Int>): SubtitleTrack {
        val f = track.first.getTrackFormat(track.second)
        return SubtitleTrack(f.language, f.label, f.selectionFlags and C.SELECTION_FLAG_FORCED != 0)
    }

    private fun showSubtitles(off: Boolean) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, off).build()
    }

    /** What was picked for this file before; else what the file has; else a download. */
    private fun chooseSubtitles(tracks: Tracks) {
        if (subtitlesChosen || tracks.groups.isEmpty()) return
        subtitlesChosen = true
        val list = tracks(C.TRACK_TYPE_TEXT)
        val found = list.map { describe(it) }
        fun select(index: Int) {
            showSubtitles(off = false)
            pickTrack(C.TRACK_TYPE_TEXT, list[index])
        }
        val saved = SubtitleMemory.get(this, subtitleKey)
        if (saved?.off == true) return showSubtitles(off = true)
        if (downloaded != null) {
            val index = found.indexOfFirst { it.label?.startsWith(Subtitles.LABEL) == true }
            if (index >= 0) return select(index)
        }
        if (saved != null && saved.path == null) {
            val index = Subtitles.match(found, SubtitleTrack(saved.language, saved.label, saved.forced))
            if (index != null) return select(index)
        }
        val wanted = Subtitles.wanted(Settings.get(this, "subtitle_languages"), intent.getStringExtra("language"))
        val have = Subtitles.existing(found, wanted)
        if (have != null) return select(have)
        if (Settings.on(this, "subtitles")) download(asked = false)
    }

    private fun download(asked: Boolean) {
        if (Settings.get(this, "opensubtitles_api_key").isEmpty()) {
            toast("Add your OpenSubtitles key in Settings to download subtitles")
            return
        }
        if (asked) toast("Looking for subtitles…")
        val job = ++subtitleJob
        val request = SubtitleRequest(
            intent.data.toString(), videoName, titleId, season, episode,
            intent.getStringExtra("language"), player?.videoFormat?.frameRate ?: -1f, HashSet(tried),
        )
        val app = applicationContext
        Api.load({ Subtitles.fetch(app, request) }) { reply ->
            val p = player
            if (job != subtitleJob || p == null) return@load
            val got = reply.getOrElse {
                toast("Subtitles: ${it.message}")
                return@load
            }
            tried.add(got.fileId)
            downloaded = SubtitleChoice(language = got.language, path = got.path, video = videoName)
            SubtitleMemory.set(this, subtitleKey, downloaded!!)
            // the player only takes a new subtitle file along with the video
            subtitlesChosen = false
            val at = p.currentPosition
            p.setMediaItem(build(), at)
            toast("${Subtitles.languageName(got.language)} subtitles loaded (${got.fit})")
        }
    }

    private fun toast(message: String) =
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    private fun draw() {
        val p = player ?: return
        val duration = p.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        controls.update(
            p.currentPosition, duration, p.bufferedPosition,
            p.playWhenReady && p.playbackState != Player.STATE_ENDED,
            p.playbackState == Player.STATE_BUFFERING, extras.segments,
        )
    }

    /** Saves the place, for Resume and Continue watching. */
    private fun remember() {
        if (awaitingStartChoice) return
        val p = player ?: return
        if (titleId == 0 || p.duration == C.TIME_UNSET || p.duration <= 0) return
        Library.save(
            this,
            Watched(
                intent.title().copy(tv = season >= 0), season, episode,
                intent.getStringExtra("episodeName") ?: "", p.currentPosition, p.duration,
            ),
        )
    }

    override fun playPause() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.playWhenReady = !p.playWhenReady || p.playbackState == Player.STATE_ENDED
        draw()
        controls.keep()
    }

    override fun seekTo(position: Long) {
        val p = player ?: return
        val end = p.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        p.seekTo(position.coerceIn(0, end))
        draw()
        controls.keep()
    }

    override fun seekBy(amount: Long) = seekTo((player?.currentPosition ?: 0) + amount)

    private fun tracks(type: Int): List<Pair<Tracks.Group, Int>> = player?.currentTracks?.groups.orEmpty()
        .filter { it.type == type }
        .flatMap { group -> (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it } }

    private fun trackName(f: Format): String {
        val language = f.language?.takeIf { it != "und" }
            ?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH) }
        val sound = when (f.channelCount) {
            Format.NO_VALUE -> null
            1 -> "Mono"
            2 -> "Stereo"
            6 -> "5.1"
            8 -> "7.1"
            else -> "${f.channelCount} channels"
        }
        val codec = f.sampleMimeType?.substringAfter('/')?.removePrefix("x-")?.uppercase()
            ?.takeIf { sound != null }
        return listOfNotNull(language, f.label, sound, codec).distinct().joinToString(" · ").ifEmpty { "Unnamed" }
    }

    private fun pickTrack(type: Int, chosen: Pair<Tracks.Group, Int>) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(chosen.first.mediaTrackGroup, chosen.second))
            .build()
    }

    override fun audio() {
        val list = tracks(C.TRACK_TYPE_AUDIO)
        val selected = list.indexOfFirst { (g, i) -> g.isTrackSelected(i) }
        controls.choose("Audio", list.map { (g, i) -> trackName(g.getTrackFormat(i)) }, selected) {
            pickTrack(C.TRACK_TYPE_AUDIO, list[it])
        }
    }

    override fun subtitles() {
        val list = tracks(C.TRACK_TYPE_TEXT)
        val off = player?.trackSelectionParameters?.disabledTrackTypes?.contains(C.TRACK_TYPE_TEXT) == true
        val selected = if (off) 0 else list.indexOfFirst { (g, i) -> g.isTrackSelected(i) } + 1
        val names = listOf("Off") + list.map { (g, i) -> trackName(g.getTrackFormat(i)) } +
            if (downloaded == null) "Download subtitles" else "Download a different one"
        controls.choose("Subtitles", names, selected) { choice ->
            when {
                choice == 0 -> {
                    subtitleJob++
                    showSubtitles(off = true)
                    SubtitleMemory.set(this, subtitleKey, SubtitleChoice(off = true))
                }
                choice > list.size -> {
                    showSubtitles(off = false)
                    download(asked = true)
                }
                else -> {
                    subtitleJob++
                    showSubtitles(off = false)
                    pickTrack(C.TRACK_TYPE_TEXT, list[choice - 1])
                    val track = describe(list[choice - 1])
                    val own = downloaded
                    SubtitleMemory.set(
                        this, subtitleKey,
                        if (own != null && track.label?.startsWith(Subtitles.LABEL) == true) own
                        else SubtitleChoice(language = track.language, label = track.label, forced = track.forced),
                    )
                }
            }
        }
    }

    override fun speed() {
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        val now = speeds.indexOf(player?.playbackParameters?.speed ?: 1f)
        controls.choose("Speed", speeds.map { if (it == 1f) "Normal" else "$it×" }, now) {
            player?.setPlaybackSpeed(speeds[it])
        }
    }

    override fun picture() {
        val modes = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
        )
        controls.choose("Picture", listOf("Fit", "Zoom to fill", "Stretch"), modes.indexOf(view.resizeMode)) {
            view.resizeMode = modes[it]
        }
    }

    /** Lists who is in this, beside the picture, which carries on playing. */
    override fun xray() {
        if (titleId == 0) return
        controls.hide()
        extras.panelOpen = true
        cast.open(season >= 0, titleId, season, episode)
        dockCast()
    }

    private fun dockCast() {
        val screen = window.decorView
        val width = if (screen.width > 0) screen.width else resources.displayMetrics.widthPixels
        val height = if (screen.height > 0) screen.height else resources.displayMetrics.heightPixels
        cast.dock(stage, width, height)
    }

    /** Takes the panel away and gives the picture the whole screen again. */
    private fun hideCast() {
        cast.close()
        extras.panelOpen = false
        dockCast()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // once the screen has its new size
        window.decorView.post { dockCast() }
    }

    private fun closeCast() {
        if (!cast.isOpen) return
        hideCast()
        controls.show()
    }

    override fun nextEpisode() = extras.nextNow()

    override fun similar() = extras.openSimilar()

    override fun info() {
        info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        refresh()
    }

    override fun back() = finish()

    /** Phones get an explicit landscape action; TVs/tablets retain their native orientation. */
    override fun fullscreen() {
        if (Ui.wide(this)) return
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        controls.show()
    }

    override fun visibility(visible: Boolean) {
        if (visible) draw() else extras.controlsHidden()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val key = event.keyCode
        if (cast.isOpen) {
            when (key) {
                KeyEvent.KEYCODE_BACK -> if (event.action == KeyEvent.ACTION_UP && !cast.back()) closeCast()
                // the remote's playback keys still work, with the panel left open
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (down && event.repeatCount == 0) playPause()
                KeyEvent.KEYCODE_MEDIA_PLAY -> if (down) player?.playWhenReady = true
                KeyEvent.KEYCODE_MEDIA_PAUSE -> if (down) player?.playWhenReady = false
                KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) seekBy(-10_000)
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) seekBy(10_000)
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        when (key) {
            KeyEvent.KEYCODE_MENU -> {
                if (!down) info()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && event.repeatCount == 0) {
                    when (key) {
                        KeyEvent.KEYCODE_MEDIA_PLAY -> player?.playWhenReady = true
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> player?.playWhenReady = false
                        else -> playPause()
                    }
                    controls.show()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) {
                    seekBy(if (key == KeyEvent.KEYCODE_MEDIA_REWIND) -10_000 else 10_000)
                    controls.show(focusSeek = true)
                }
                return true
            }
            // Back closes the list, then the controls, then a card or button, then the player
            KeyEvent.KEYCODE_BACK -> {
                if (event.action == KeyEvent.ACTION_UP) {
                    when {
                        controls.choosing -> controls.closeChoices()
                        controls.visible -> controls.hide()
                        !extras.dismiss() -> finish()
                    }
                }
                return true
            }
        }
        if (controls.visible) {
            controls.keep()
            return super.dispatchKeyEvent(event)
        }
        if (extras.handles(event)) return super.dispatchKeyEvent(event)
        when (key) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && event.repeatCount == 0) {
                    playPause()
                    controls.show()
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down) {
                    seekBy(if (key == KeyEvent.KEYCODE_DPAD_LEFT) -10_000 else 10_000)
                    controls.show(focusSeek = true)
                }
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (down) controls.show()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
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
            append("Press Menu or Info to hide this")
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
