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

/** Home: a picture of the focused title above rows of things to watch. */
class MainActivity : Activity() {
    private lateinit var picture: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroAbout: LinearLayout
    private lateinit var heroText: TextView
    private lateinit var heroButton: TextView
    private lateinit var watching: LinearLayout
    private lateinit var mine: LinearLayout
    private lateinit var shelves: LinearLayout
    private var hero: Title? = null
    private var loadedFor = ""
    private var placed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val side = Ui.side(this)
        val wide = Ui.wide(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        picture = Ui.backdrop(this, root)

        val page = Ui.column(this)
        page.fitsSystemWindows = true
        // the scrolling rows must stay inside their own area
        page.clipChildren = true
        root.addView(page, FrameLayout.LayoutParams(-1, -1))

        val bar = Ui.line(this)
        bar.setPadding(side, Ui.dp(this, 18), side, 0)
        bar.addView(Ui.text(this, if (wide) "MediaHub" else "", 20f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(0, -2, 1f))
        fun tab(label: String, screen: Class<*>) = bar.addView(
            Ui.space(this, Ui.pill(this, label) { startActivity(Intent(this, screen)) }, start = 8),
        )
        tab("Search", SearchActivity::class.java)
        tab("Settings", SettingsActivity::class.java)
        tab("Open link", LinkActivity::class.java)
        page.addView(bar)

        // the focused title: fixed above the rows on a TV, scrolling with them on a phone
        val about = Ui.column(this)
        about.gravity = android.view.Gravity.BOTTOM
        about.setPadding(side, 0, side, Ui.dp(this, 8))
        val width = if (wide) Ui.dp(this, 480) else -1
        heroTitle = Ui.text(this, "", if (wide) 30f else 24f, bold = true, lines = 2)
        heroAbout = Ui.line(this)
        heroText = Ui.text(this, "", 13f, Ui.DIM, lines = if (wide) 3 else 2)
        heroText.setLineSpacing(0f, 1.2f)
        heroButton = Ui.pill(this, "View details", primary = true) { hero?.let { Ui.open(this, it) } }
        about.addView(heroTitle, LinearLayout.LayoutParams(width, -2))
        about.addView(heroAbout, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@MainActivity, 8) })
        about.addView(heroText, LinearLayout.LayoutParams(width, -2).apply { topMargin = Ui.dp(this@MainActivity, 8) })
        // a remote opens the card it is on; the button is for touch
        if (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK
            != android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        ) {
            about.addView(heroButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@MainActivity, 10) })
        }

        val rows = Ui.column(this)
        if (wide) {
            page.addView(about, LinearLayout.LayoutParams(-1, 0, 0.9f))
        } else {
            val height = Ui.dp(this, resources.configuration.screenHeightDp * 2 / 5)
            rows.addView(about, LinearLayout.LayoutParams(-1, height))
        }
        watching = Ui.column(this)
        mine = Ui.column(this)
        shelves = Ui.column(this)
        rows.addView(watching)
        rows.addView(mine)
        rows.addView(shelves)
        page.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(rows)
        }, LinearLayout.LayoutParams(-1, 0, if (wide) 1.1f else 1f).apply { topMargin = Ui.dp(this@MainActivity, 8) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val key = Settings.get(this, "tmdb_api_key")
        if (key.isEmpty()) {
            welcome()
        } else if (key != loadedFor) {
            loadedFor = key
            fill()
        }
        personal()
    }

    private fun welcome() {
        loadedFor = ""
        hero = null
        heroTitle.text = "Welcome to MediaHub"
        heroAbout.removeAllViews()
        heroText.text = "Add your keys in Settings to start. You can paste your whole mediahub.conf there."
        heroButton.visibility = View.GONE
        shelves.removeAllViews()
    }

    private fun show(t: Title, note: String = "") {
        hero = t
        heroButton.visibility = View.VISIBLE
        heroTitle.text = t.name
        Ui.chips(this, heroAbout, listOf(note, t.year, if (t.tv) "Series" else "Film"))
        heroText.text = t.overview
        Ui.load(picture, t.backdrop, "w1280")
        Ratings.title(this, t.tv, t.id) {
            if (hero?.id != t.id) return@title
            Ui.chips(this, heroAbout, listOf(note, t.year, if (t.tv) "Series" else "Film") +
                it.label(t.rating).split("   "))
        }
    }

    private fun shelf(into: LinearLayout, name: String): LinearLayout {
        into.addView(Ui.text(this, name, 16f, bold = true).apply {
            setPadding(Ui.side(this@MainActivity), Ui.dp(this@MainActivity, 10), 0, 0)
        })
        return Ui.strip(this, into)
    }

    /** Continue watching and My list change while other screens are open. */
    private fun personal() {
        val focused = currentFocus
        watching.removeAllViews()
        mine.removeAllViews()
        val resume = Library.continueWatching(this).take(15)
        if (resume.isNotEmpty()) {
            val cards = shelf(watching, "Continue watching")
            for (w in resume) {
                val where = if (w.title.tv) "S%02dE%02d".format(w.season, w.episode) else "Film"
                val left = ((w.duration - w.position) / 60_000).coerceAtLeast(0)
                val state = if (w.finished) "$where · next episode" else "$where · $left min left"
                val (card, _) = Ui.card(this, w.title.backdrop ?: w.title.poster, w.title.name, state, 192, 108,
                    size = "w500", progress = w.progress, onFocus = { show(w.title, where) }) {
                    Ui.open(this, w.title)
                }
                cards.addView(card)
            }
            if (hero == null) show(resume.first().title)
        }
        val saved = Library.myList(this)
        if (saved.isNotEmpty()) {
            val cards = shelf(mine, "My list")
            for (t in saved) cards.addView(Ui.titleCard(this, t, onFocus = { show(t) }))
        }
        if (focused != null && !focused.isAttachedToWindow) first(watching)
    }

    private fun first(rows: LinearLayout) {
        val strip = rows.getChildAt(1) as? android.widget.HorizontalScrollView ?: return
        (strip.getChildAt(0) as LinearLayout).getChildAt(0)?.requestFocus()
    }

    private fun fill() {
        shelves.removeAllViews()
        val lists = listOf(
            Triple("Trending films", "/trending/movie/week", false),
            Triple("Trending shows", "/trending/tv/week", true),
            Triple("Popular films", "/movie/popular", false),
            Triple("Popular shows", "/tv/popular", true),
            Triple("Top rated films", "/movie/top_rated", false),
            Triple("Top rated shows", "/tv/top_rated", true),
        )
        placed = false
        lists.forEachIndexed { index, (name, path, tv) ->
            val box = Ui.column(this)
            shelves.addView(box)
            val cards = shelf(box, name)
            Api.load({ Api.list(this, path, tv) }) { reply ->
                if (isDestroyed) return@load
                val titles = reply.getOrElse {
                    cards.addView(Ui.text(this, it.message ?: "Could not load", 13f, Ui.DIM))
                    return@load
                }
                for (t in titles) cards.addView(Ui.titleCard(this, t, onFocus = { show(t) }))
                if (index == 0) {
                    if (hero == null && titles.isNotEmpty()) show(titles.first())
                    if (!placed) {
                        placed = true
                        if (watching.childCount > 0) first(watching) else cards.getChildAt(0)?.requestFocus()
                    }
                }
            }
        }
    }
}
