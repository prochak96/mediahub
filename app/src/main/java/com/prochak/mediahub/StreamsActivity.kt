package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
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
                return@load draw()
            }
            val type = if (season == null) "movie" else "series"
            val streamId = Streams.streamId(imdb, season, episode)
            val fetch = listOf(
                { Api.torrentio(this, type, streamId) },
                { Api.aioStreams(this, type, streamId) },
            )
            fetch.forEachIndexed { i, request ->
                Api.load({ Streams.collect(request(), title.language, title.name, screen) }) {
                    found[i] = it
                    if (!isDestroyed) draw()
                }
            }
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
        row.addView(top)
        row.addView(Ui.space(this, Ui.text(this, s.file, 12f, Ui.DIM, lines = 2), top = 8))
        row.isFocusable = true
        row.isClickable = true
        row.setOnClickListener { play(s) }
        Ui.lift(row, 1.02f)
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@StreamsActivity, 8) }
        return row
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
