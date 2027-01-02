package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A film or show: artwork, ratings, play, seasons and episodes, more like it. */
class DetailsActivity : Activity() {
    private lateinit var title: Title
    private lateinit var picture: ImageView
    private lateinit var facts: LinearLayout
    private lateinit var scores: LinearLayout
    private lateinit var overview: TextView
    private lateinit var cast: TextView
    private lateinit var play: TextView
    private lateinit var listed: TextView
    private lateinit var seasonTabs: LinearLayout
    private lateinit var episodes: LinearLayout
    private lateinit var similar: LinearLayout
    private var seasons: List<Season> = emptyList()
    private var season = -1
    /** What the Play button starts: season and episode, or nulls for a film. */
    private var target: Pair<Int, Episode>? = null
    private var request = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = intent.title()
        season = savedInstanceState?.getInt("season", -1) ?: -1
        val side = Ui.side(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        picture = Ui.backdrop(this, root)
        Ui.load(picture, title.backdrop, "w1280")

        val page = Ui.column(this)
        page.setPadding(0, Ui.dp(this, if (Ui.wide(this)) 44 else 120), 0, Ui.dp(this, 32))
        root.addView(ScrollView(this).apply {
            fitsSystemWindows = true
            isVerticalScrollBarEnabled = false
            addView(page)
        })

        val head = Ui.column(this)
        head.setPadding(side, 0, side, 0)
        val width = if (Ui.wide(this)) Ui.dp(this, 560) else -1
        fun add(view: View, top: Int, w: Int = width) =
            head.addView(view, LinearLayout.LayoutParams(w, -2).apply { topMargin = Ui.dp(this@DetailsActivity, top) })
        add(Ui.pill(this, "← Back") { finish() }, 0, -2)
        add(Ui.text(this, title.name, if (Ui.wide(this)) 36f else 28f, bold = true, lines = 2), 0)
        facts = Ui.line(this)
        add(facts, 12, -2)
        scores = Ui.line(this)
        add(scores, 8, -2)
        overview = Ui.text(this, title.overview, 14f, 0xFFD5DAE3.toInt(), lines = 4)
        overview.setLineSpacing(0f, 1.25f)
        add(overview, 14)
        cast = Ui.text(this, "", 12f, Ui.DIM, lines = 1)
        add(cast, 10)

        val buttons = Ui.line(this)
        play = Ui.pill(this, "▶  Play", primary = true) { start(target) }
        buttons.addView(play)
        listed = Ui.pill(this, "") {
            Library.toggle(this, title)
            drawListed()
        }
        buttons.addView(Ui.space(this, listed, start = 10))
        buttons.addView(Ui.space(this, Ui.pill(this, if (Ui.wide(this)) "More like this" else "Similar") {
            startActivity(Intent(this, SimilarActivity::class.java).putTitle(title))
        }, start = 10))
        add(buttons, 18, -2)
        page.addView(head)

        seasonTabs = Ui.column(this)
        episodes = Ui.column(this)
        similar = Ui.column(this)
        page.addView(seasonTabs)
        page.addView(episodes)
        page.addView(similar)
        setContentView(root)

        drawListed()
        drawFacts(null)
        play.requestFocus()
        Ratings.title(this, title.tv, title.id) { Ui.ratingChips(this, scores, it.label(title.rating)) }
        Api.load({ Api.detail(this, title.tv, title.id) }) { reply ->
            val detail = reply.getOrNull() ?: return@load
            drawFacts(detail)
            if (overview.text.isEmpty()) overview.text = detail.title.overview
            if (title.backdrop == null) Ui.load(picture, detail.title.backdrop, "w1280")
            if (detail.cast.isNotEmpty()) cast.text = "Starring  " + detail.cast.joinToString(", ")
        }
        loadSimilar()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("season", season)
    }

    override fun onResume() {
        super.onResume()
        // progress may have moved on in the player
        if (title.tv) resumeShow() else resumeFilm()
    }

    private fun drawListed() {
        listed.text = if (Library.listed(this, title)) "✓  In my list" else "+  My list"
    }

    private fun drawFacts(detail: Detail?) {
        val runtime = detail?.runtime ?: 0
        val length = when {
            runtime <= 0 -> ""
            runtime >= 60 -> "${runtime / 60}h ${runtime % 60}m"
            else -> "${runtime}m"
        }
        Ui.chips(this, facts, listOf(title.year, length, if (title.tv) "Series" else "Film"))
        if (detail != null && detail.genres.isNotEmpty()) {
            facts.addView(Ui.text(this, detail.genres.joinToString(" · "), 12f, Ui.DIM, lines = 1))
        }
    }

    private fun resumeFilm() {
        val at = Library.progress(this, title, -1, -1)
        play.text = if (at?.started == true) "▶  Resume" else "▶  Play"
    }

    private fun resumeShow() {
        val last = Library.history(this).firstOrNull { it.title.tv && it.title.id == title.id }
        val mine = ++request
        Api.load({
            val all = Api.seasons(this, title.id)
            // carry on with the last episode, or the one after it
            val wanted = when {
                last == null -> null
                !last.finished -> last.season to last.episode
                else -> Api.nextEpisode(this, title.id, last.season, last.episode)
                    ?.let { it.first to it.second.number } ?: (last.season to last.episode)
            }
            val number = wanted?.first ?: all.firstOrNull()?.number ?: 1
            val list = Api.episodes(this, title.id, number)
            val episode = list.firstOrNull { it.number == wanted?.second } ?: list.firstOrNull { it.available }
            Triple(all, episode?.let { number to it }, list)
        }) { reply ->
            if (mine != request || isDestroyed) return@load
            val (all, next, list) = reply.getOrElse {
                episodes.removeAllViews()
                episodes.addView(message(it.message ?: "Could not load episodes"))
                return@load
            }
            seasons = all
            Library.setSeasonTotals(this, title, all)
            target = next
            play.text = next?.let {
                val verb = if (last != null && !last.finished && last.started) "Resume" else "Play"
                "▶  %s S%02dE%02d".format(verb, it.first, it.second.number)
            } ?: "▶  Play"
            val keep = episodes.hasFocus() || seasonTabs.hasFocus()
            if (season == -1) season = next?.first ?: all.firstOrNull()?.number ?: 1
            drawTabs()
            if (season == next?.first) drawEpisodes(list, keep) else loadSeason(keep)
        }
    }

    private fun message(text: String) = Ui.text(this, text, 13f, Ui.DIM).apply {
        setPadding(Ui.side(this@DetailsActivity), Ui.dp(this@DetailsActivity, 12), 0, 0)
    }

    private fun drawTabs() {
        val focused = seasonTabs.hasFocus()
        seasonTabs.removeAllViews()
        val row = Ui.strip(this, seasonTabs)
        for (s in seasons) {
            val name = if (s.number == 0) "Specials" else "Season ${s.number}"
            val label = if (s.number >= 0 && Library.isMarkedWatched(this, title, s.number, -1)) "$name  ✓" else name
            val tab = Ui.pill(this, label, selected = s.number == season) {
                season = s.number
                drawTabs()
                loadSeason(false)
            }
            tab.setOnLongClickListener {
                showWatchActions(this, title, s.number, -1, name) {
                    drawTabs()
                    if (season == s.number) loadSeason(true)
                }
                true
            }
            row.addView(Ui.space(this, tab, end = 10))
            if (focused && s.number == season) tab.requestFocus()
        }
        Ui.space(this, seasonTabs, top = 14)
    }

    private fun loadSeason(keep: Boolean) {
        val wanted = season
        Api.load({ Api.episodes(this, title.id, wanted) }) { reply ->
            if (wanted != season || isDestroyed) return@load
            drawEpisodes(reply.getOrDefault(emptyList()), keep)
        }
    }

    private fun drawEpisodes(list: List<Episode>, keep: Boolean) {
        episodes.removeAllViews()
        if (list.isEmpty()) {
            episodes.addView(message("No episodes listed."))
            return
        }
        val row = Ui.strip(this, episodes)
        val shown = season
        val captions = HashMap<Int, TextView>()
        val percentages = HashMap<Int, Int>()
        var current: View? = null
        for (e in list) {
            val watched = Library.progress(this, title, shown, e.number)
            val progress = watched?.progress ?: 0f
            val percent = watched?.takeIf { it.position > 0L }?.let { (it.progress * 100).toInt() }
            if (percent != null) percentages[e.number] = percent
            val about = if (e.available) e.aired else "Not aired yet ${e.aired}".trim()
            val (card, under) = Ui.card(this, e.still, "${e.number}. ${e.name}",
                percent?.let { "$it% watched · $about" } ?: about, 224, 126,
                size = "w500", progress = progress) {
                if (e.available) start(shown to e)
            }
            card.addView(Ui.text(this, e.overview, 11f, Ui.DIM, lines = 3),
                LinearLayout.LayoutParams(Ui.dp(this, 224), -2).apply { topMargin = Ui.dp(this@DetailsActivity, 6) })
            if (Library.isMarkedWatched(this, title, shown, e.number)) {
                val art = card.getChildAt(0) as? FrameLayout
                art?.addView(Ui.text(this, "✓", 15f, android.graphics.Color.WHITE, bold = true).apply {
                    background = Ui.shape(this@DetailsActivity, 0xCC16834A.toInt(), 16)
                    gravity = android.view.Gravity.CENTER
                    setPadding(Ui.dp(this@DetailsActivity, 6), Ui.dp(this@DetailsActivity, 4),
                        Ui.dp(this@DetailsActivity, 6), Ui.dp(this@DetailsActivity, 4))
                }, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.END).apply {
                    topMargin = Ui.dp(this@DetailsActivity, 6); marginEnd = Ui.dp(this@DetailsActivity, 6)
                })
            }
            card.setOnLongClickListener {
                showWatchActions(this, title, shown, e.number, e.name) { drawEpisodes(list, true) }
                true
            }
            if (!e.available) card.alpha = 0.45f
            captions[e.number] = under
            row.addView(card)
            if (target?.first == shown && target?.second?.number == e.number) current = card
        }
        // bring the episode Play would start into view
        current?.let { view -> view.post { if (keep) view.requestFocus() else (row.parent as View).scrollTo(view.left - Ui.side(this), 0) } }
        Ratings.season(this, title.id, shown) { found ->
            for (e in list.filter { it.available }) {
                val label = Scores.rating(found[e.number], e.rating) ?: continue
                captions[e.number]?.text = listOfNotNull(label, percentages[e.number]?.let { "$it% watched" }, e.aired)
                    .filter { it.isNotEmpty() }.joinToString("  · ")
            }
        }
    }

    private fun loadSimilar() {
        Api.load({ Api.recommendations(this, title.tv, title.id) }) { reply ->
            val titles = reply.getOrNull().orEmpty()
            if (titles.isEmpty() || isDestroyed) return@load
            similar.addView(Ui.text(this, "More like this", 16f, bold = true).apply {
                setPadding(Ui.side(this@DetailsActivity), Ui.dp(this@DetailsActivity, 18), 0, 0)
            })
            val row = Ui.strip(this, similar)
            for (t in titles) row.addView(Ui.titleCard(this, t))
        }
    }

    /** Stream links for the film, or for one episode. */
    private fun start(episode: Pair<Int, Episode>?) {
        if (title.tv && episode == null) return
        val links = Intent(this, StreamsActivity::class.java).putTitle(title)
        episode?.let { (number, e) ->
            links.putExtra("season", number).putExtra("episode", e.number)
                .putExtra("episodeName", e.name).putExtra("episodeRating", e.rating)
        }
        startActivity(links)
    }
}
