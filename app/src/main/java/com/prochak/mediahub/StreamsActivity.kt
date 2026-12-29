package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout

/** Stream links for a film or an episode, one tab per source, best first. */
class StreamsActivity : Activity() {
    private val sources = listOf("Torrentio", "AIOStreams")
    private val found = arrayOfNulls<Result<List<Stream>>>(2)
    private var tab = 0
    private lateinit var tabs: LinearLayout
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra("id", 0)
        val name = intent.getStringExtra("name") ?: ""
        val language = intent.getStringExtra("language") ?: "en"
        val season = intent.getIntExtra("season", -1).takeIf { it >= 0 }
        val episode = intent.getIntExtra("episode", -1).takeIf { it >= 0 }
        val heading = if (season == null) name
        else "%s  S%02dE%02d · %s".format(name, season, episode, intent.getStringExtra("episodeName") ?: "")

        val page = Ui.page(this, heading)
        val rating = intent.getDoubleExtra("rating", 0.0)
        val scores = Ui.text(this, "", 15f)
        page.addView(scores)
        var title = ""
        var one = ""
        fun showScores() {
            scores.text = listOf(one, title).filter { it.isNotEmpty() }.joinToString("\n")
        }
        Ratings.title(this, season != null, id) {
            val label = it.label(rating)
            title = if (season == null || label.isEmpty()) label else "Show:  $label"
            showScores()
        }
        if (season != null && episode != null) {
            val own = intent.getDoubleExtra("episodeRating", 0.0)
            Ratings.season(this, id, season) { found ->
                one = Scores.rating(found[episode], own)?.let { "This episode:  $it" } ?: ""
                showScores()
            }
        }
        if (season == null) {
            page.addView(Ui.row(this, "More like this") {
                startActivity(Intent(intent).setClass(this, SimilarActivity::class.java).putExtra("tv", false))
            })
        }

        tabs = LinearLayout(this)
        list = Ui.column(this)
        page.addView(tabs)
        page.addView(list)
        if (Settings.get(this, "torbox_key").isEmpty()) tab = 1
        draw()

        val screen = Ui.screen(this)
        Api.load({ Api.imdbId(this, season != null, id) }) { reply ->
            val imdb = reply.getOrElse { error ->
                found.indices.forEach { found[it] = Result.failure(error) }
                return@load draw()
            }
            val type = if (season == null) "movie" else "series"
            val streamId = Streams.streamId(imdb, season, episode)
            val fetch = listOf(
                { Api.torrentio(this, type, streamId) },
                { Api.aioStreams(this, type, streamId) },
            )
            fetch.forEachIndexed { i, request ->
                Api.load({ Streams.collect(request(), language, name, screen) }) {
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
            val button = Ui.row(this, (if (i == tab) "● " else "") + name + count) {
                tab = i
                draw()
            }
            tabs.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = Ui.dp(this@StreamsActivity, 8) })
        }
        focusedTab?.let { tabs.getChildAt(it).requestFocus() }

        list.removeAllViews()
        val result = found[tab]
        val streams = result?.getOrNull()
        val message = when {
            result == null -> "Searching…"
            streams == null -> result.exceptionOrNull()?.message ?: "Request failed"
            streams.isEmpty() -> "Nothing cached found."
            else -> null
        }
        if (message != null) {
            list.addView(Ui.text(this, message, 14f, Ui.DIM))
            if (focusedRow != null) tabs.getChildAt(tab).requestFocus()
            return
        }
        for (s in streams!!) {
            val title = if (s.size.isEmpty()) s.label else "${s.label}   —   ${s.size}"
            list.addView(Ui.row(this, title, s.file) { play(s) })
        }
        if (focusedTab == null) list.getChildAt(focusedRow?.coerceAtMost(list.childCount - 1) ?: 0)?.requestFocus()
    }

    private fun play(stream: Stream) {
        startActivity(
            Intent(this, PlayerActivity::class.java).setData(Uri.parse(stream.url))
                .putExtra(PlayerActivity.EXTRA_LANGUAGE, intent.getStringExtra("language") ?: "en")
                .putExtra(PlayerActivity.EXTRA_REMEMBER, false)
                // for skip buttons, the next episode and More Like This
                .putExtra("id", intent.getIntExtra("id", 0))
                .putExtra("name", intent.getStringExtra("name"))
                .putExtra("rating", intent.getDoubleExtra("rating", 0.0))
                .putExtra("season", intent.getIntExtra("season", -1))
                .putExtra("episode", intent.getIntExtra("episode", -1))
                .putExtra("source", tab)
                .putExtra("file", stream.file),
        )
    }
}
