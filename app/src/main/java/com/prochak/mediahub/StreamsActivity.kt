package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView

/** Stream links for a film or an episode, one tab per source, best first. */
class StreamsActivity : Activity() {
    private val sources = listOf("Torrentio", "AIOStreams", "TorBox library")
    private val found = arrayOfNulls<Result<List<Stream>>>(3)
    private var tab = 0
    private lateinit var tabs: LinearLayout
    private lateinit var list: LinearLayout
    /** Why there is no digital release yet; empty once known to be fine; null while unknown. */
    private var release: String? = null
    private var mustWait = false
    /** Temporary per-screen override; keep the release verdict so links can be hidden again. */
    private var showAnyway = false
    private var pendingDownload: Stream? = null
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val downloadRequest = 731

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.title()
        val season = intent.getIntExtra("season", -1).takeIf { it >= 0 }
        val episode = intent.getIntExtra("episode", -1).takeIf { it >= 0 }
        val wide = Ui.wide(this)

        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        Ui.load(Ui.backdrop(this, root), title.backdrop, "w1280")
        val body = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(Ui.side(this@StreamsActivity), Ui.dp(this@StreamsActivity, 28), Ui.side(this@StreamsActivity), 0)
            fitsSystemWindows = true
        }
        root.addView(body)

        // what is being played
        val head = Ui.column(this)
        head.addView(Ui.pill(this, "← Back") { finish() }, LinearLayout.LayoutParams(-2, -2).apply {
            bottomMargin = Ui.dp(this@StreamsActivity, 14)
        })
        head.addView(Ui.text(this, title.name, 24f, bold = true, lines = 3))
        val sub = if (season == null) title.year
        else "S%02dE%02d · %s".format(season, episode, intent.getStringExtra("episodeName") ?: "")
        head.addView(Ui.space(this, Ui.text(this, sub, 14f, Ui.DIM, lines = 2), top = 6))
        val own = Ui.line(this)
        val show = Ui.line(this)
        head.addView(Ui.space(this, own, top = 12))
        head.addView(Ui.space(this, show, top = 6))
        val rating = intent.getDoubleExtra("rating", 0.0)
        Ratings.title(this, season != null, title.id) {
            Ui.ratingChips(this, if (season == null) own else show, it.label(rating))
            if (season != null && show.childCount > 0) {
                show.addView(Ui.space(this, Ui.text(this, "Show", 12f, Ui.DIM), end = 8), 0)
            }
        }
        if (season != null && episode != null) {
            val tmdb = intent.getDoubleExtra("episodeRating", 0.0)
            Ratings.season(this, title.id, season) { found ->
                Ui.chips(this, own, listOf(Scores.rating(found[episode], tmdb) ?: ""))
                if (own.childCount > 0) own.addView(Ui.space(this, Ui.text(this, "Episode", 12f, Ui.DIM), end = 8), 0)
            }
        }
        if (wide) {
            val overview = Ui.text(this, title.overview, 13f, Ui.DIM, lines = 8)
            overview.setLineSpacing(0f, 1.2f)
            head.addView(Ui.space(this, overview, top = 14))
        }
        body.addView(head, LinearLayout.LayoutParams(if (wide) Ui.dp(this, 260) else -1, -2).apply {
            if (wide) marginEnd = Ui.dp(this@StreamsActivity, 32)
        })

        val links = Ui.column(this)
        tabs = Ui.line(this)
        list = Ui.column(this)
        list.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), Ui.dp(this, 28))
        // three tabs don't fit across a narrow phone, so they scroll
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            addView(tabs)
        }
        tabs.setPadding(0, Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4))
        links.addView(tabScroll, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = if (wide) 0 else Ui.dp(this@StreamsActivity, 16)
            marginStart = Ui.dp(this@StreamsActivity, 6)
        })
        links.clipChildren = true
        links.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(list)
        }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = Ui.dp(this@StreamsActivity, 6) })
        body.addView(links, if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        if (Settings.get(this, "torbox_key").isEmpty()) tab = 1
        draw()

        val screen = Ui.screen(this)
        if (!Settings.on(this, "releasefilter")) release = ""
        mustWait = season == null && Release.recent(title.year)
        // the library is matched by name, so it needs no IMDb id
        Api.load({
            Streams.fromLibrary(
                Api.torboxLibrary(this), title.name, title.year, season, episode,
                title.language, screen, Settings.get(this, "torbox_key"),
            )
        }) {
            found[2] = it
            if (!isDestroyed) draw()
        }
        Api.load({ Api.imdbId(this, season != null, title.id) }) { reply ->
            val imdb = reply.getOrElse { error ->
                for (i in 0..1) found[i] = Result.failure(error)
                release = ""
                return@load draw()
            }
            val type = if (season == null) "movie" else "series"
            val streamId = Streams.streamId(imdb, season, episode)
            Api.load({ Streams.collect(Api.torrentio(this, type, streamId), title.language, title.name, screen) }) {
                found[0] = it
                if (!isDestroyed) draw()
            }
            Api.load({
                val raw = Api.aioStreams(this, type, streamId)
                Triple(
                    Streams.collect(raw, title.language, title.name, screen),
                    Release.notice(raw), raw.any { it.optString("url").isNotEmpty() },
                )
            }) { aio ->
                found[1] = aio.map { it.first }
                val notice = aio.getOrNull()?.second
                if (release == null) {
                    if (notice != null) release = notice
                    // it let results through, so it is happy; or it is an episode, which has aired
                    else if (aio.getOrNull()?.third == true || season != null) release = ""
                    else checkDates(title.id)
                }
                if (!isDestroyed) draw()
            }
        }
    }

    /** AIOStreams had nothing to say: go by TMDB's release dates. */
    private fun checkDates(film: Int) {
        Api.load({ Release.fromDates(Api.releaseDates(this, film)).orEmpty() }) {
            release = it.getOrDefault("")
            if (!isDestroyed) draw()
        }
    }

    private fun draw() {
        // keep the remote's place when the other source finishes
        val focusedTab = (0 until tabs.childCount).firstOrNull { tabs.getChildAt(it).hasFocus() }
        val focusedRow = (0 until list.childCount).firstOrNull { list.getChildAt(it).hasFocus() }
        tabs.removeAllViews()
        sources.forEachIndexed { i, name ->
            val count = found[i]?.getOrNull()?.size?.let { "  $it" } ?: ""
            val button = Ui.pill(this, name + count, selected = i == tab) {
                tab = i
                draw()
            }
            tabs.addView(Ui.space(this, button, end = 10))
        }
        focusedTab?.let { tabs.getChildAt(it).requestFocus() }

        list.removeAllViews()
        // the library holds your own files; the search tabs wait for the verdict
        val reason = release
        if (tab != 2 && !reason.isNullOrEmpty() && !showAnyway) return blocked(reason, focusedRow != null)
        if (tab != 2 && !reason.isNullOrEmpty() && showAnyway) {
            val hideAgain = Ui.pill(this, "Hide links again") {
                showAnyway = false
                draw()
            }
            list.addView(hideAgain, LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = Ui.dp(this@StreamsActivity, 10)
            })
        }
        if (tab != 2 && reason == null && mustWait) {
            list.addView(Ui.space(this, Ui.text(this, "Checking for a digital release…", 14f, Ui.DIM), top = 12))
            return
        }
        val result = found[tab]
        val streams = result?.getOrNull()
        val message = when {
            result == null -> "Searching…"
            streams == null -> result.exceptionOrNull()?.message ?: "Request failed"
            streams.isEmpty() -> if (tab == 2) "Nothing in your library for this." else "Nothing cached found."
            else -> null
        }
        if (message != null) {
            list.addView(Ui.space(this, Ui.text(this, message, 14f, Ui.DIM), top = 12))
            if (focusedRow != null) tabs.getChildAt(tab).requestFocus()
            return
        }
        for (s in streams!!) list.addView(row(s))
        if (focusedTab == null) list.getChildAt(focusedRow?.coerceAtMost(list.childCount - 1) ?: 0)?.requestFocus()
    }

    private fun blocked(reason: String, hadFocus: Boolean) {
        list.addView(Ui.space(this, Ui.text(this, "⚠  Not out digitally yet", 18f, bold = true), top = 14))
        list.addView(Ui.space(this, Ui.text(this, reason, 14f, Ui.DIM), top = 8))
        list.addView(Ui.space(this, Ui.text(this, "Links are hidden: they are likely cam recordings or fakes.", 14f, Ui.DIM), top = 8))
        val anyway = Ui.pill(this, "Show links anyway") {
            showAnyway = true
            draw()
        }
        list.addView(anyway, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@StreamsActivity, 16) })
        if (hadFocus) anyway.requestFocus()
    }

    private fun row(s: Stream): View {
        val row = Ui.column(this)
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12))
        row.background = Ui.states(Ui.shape(this, Ui.SURFACE_2, 12, -1), Ui.shape(this, 0xE6161A23.toInt(), 12))
        val top = Ui.line(this)
        // "4K · DV  •  English" becomes one chip per part
        val badges = Ui.line(this)
        Ui.chips(this, badges, s.label.split("·", "•").map { it.trim() })
        top.addView(badges, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(Ui.text(this, s.size, 14f, bold = true))
        val save = Ui.pill(this, "↓ Save", selected = true) { chooseDownloadLocation(s) }
        top.addView(save, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = Ui.dp(this@StreamsActivity, 10)
        })
        row.addView(top)
        row.addView(Ui.space(this, Ui.text(this, s.file, 12f, Ui.DIM, lines = 2), top = 8))
        row.isFocusable = true
        row.isClickable = true
        row.setOnClickListener { play(s) }
        Ui.lift(row, 1.02f)
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@StreamsActivity, 8) }
        return row
    }

    private fun chooseDownloadLocation(stream: Stream) {
        pendingDownload = stream
        val name = stream.file.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .ifBlank { "MediaHub-download.mkv" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(Intent.EXTRA_TITLE, name)
        }
        startActivityForResult(intent, downloadRequest)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != downloadRequest) return
        val stream = pendingDownload
        pendingDownload = null
        val destination = data?.data
        if (resultCode != RESULT_OK || destination == null || stream == null) return
        Toast.makeText(this, "Download started", Toast.LENGTH_SHORT).show()
        downloadExecutor.execute {
            val result = runCatching {
                val connection = (URL(stream.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 90_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "MediaHub/1.0")
                }
                try {
                    if (connection.responseCode !in 200..299) {
                        throw java.io.IOException("Server returned HTTP " + connection.responseCode)
                    }
                    val output = contentResolver.openOutputStream(destination, "w")
                        ?: throw java.io.IOException("Couldn't open the selected file")
                    connection.inputStream.use { input ->
                        output.use { target -> input.copyTo(target, 1024 * 1024) }
                    }
                } finally {
                    connection.disconnect()
                }
            }
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    val message = if (result.isSuccess) "Download complete"
                        else "Download failed: " + (result.exceptionOrNull()?.message ?: "network error")
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onDestroy() {
        downloadExecutor.shutdown()
        super.onDestroy()
    }

    private fun play(stream: Stream) {
        startActivity(
            Intent(this, PlayerActivity::class.java).setData(Uri.parse(stream.url))
                // the title travels along for skip buttons, resume and More Like This
                .putExtras(intent)
                .putExtra(PlayerActivity.EXTRA_REMEMBER, false)
                .putExtra("source", tab)
                .putExtra("file", stream.file),
        )
    }
}
