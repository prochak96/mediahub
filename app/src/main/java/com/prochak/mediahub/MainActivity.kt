package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Home: the search box, which stays at the top, over a picture of the focused title
 * and rows of things to watch. Typing swaps the rows for results.
 */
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
    private var loadedFor: String? = null
    /** Whether the rows came from Cinemeta because TMDB didn't answer. */
    private var fallback = false
    private var filling = 0
    private lateinit var input: EditText
    private lateinit var aiToggle: TextView
    private lateinit var home: LinearLayout
    private lateinit var found: ScrollView
    private lateinit var results: LinearLayout
    private lateinit var recent: LinearLayout
    private lateinit var contentArea: FrameLayout
    private lateinit var continuePage: LinearLayout
    private lateinit var myListPage: LinearLayout
    private lateinit var tabBar: LinearLayout
    private val tabButtons = LinkedHashMap<String, TextView>()
    private var activeTab = "Home"
    private val handler = Handler(Looper.getMainLooper())
    private var sequence = 0
    private var pendingSearch: java.util.concurrent.Future<*>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val side = Ui.side(this)
        val wide = Ui.wide(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            isFocusableInTouchMode = true
        }
        picture = Ui.backdrop(this, root)
        // Keep the backdrop atmospheric; it is deliberately independent of the focused title.

        val page = Ui.column(this)
        page.fitsSystemWindows = true
        // the scrolling rows must stay inside their own area
        page.clipChildren = true
        root.addView(page, FrameLayout.LayoutParams(-1, -1))

        // The search field owns its history dropdown, so suggestions float over
        // the page instead of pushing the home content down.
        val barContainer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            elevation = Ui.dp(this@MainActivity, 20).toFloat()
        }
        val bar = Ui.line(this)
        bar.setPadding(side, Ui.dp(this, 16), side, Ui.dp(this, 4))
        if (wide) bar.addView(Ui.space(this, Ui.text(this, "MediaHub", 20f, Ui.ACCENT, bold = true), end = 24))
        input = Ui.field(this, "Search titles, plot, themes, cast or paste a link", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply {
            id = 1 // keeps the text when the screen rotates
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            isFocusable = true
            isFocusableInTouchMode = true
            isEnabled = true
            setPadding(Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 10))
        }
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        aiToggle = Ui.pill(this, "", selected = Settings.on(this, "ai_search")) {
            Settings.set(this, "ai_search", if (Settings.on(this, "ai_search")) "no" else "yes")
            drawAiToggle()
            if (query.length >= 2 && !looksLikeLink(query)) search(query)
        }.apply {
            textSize = 11f
            setPadding(Ui.dp(this@MainActivity, 11), Ui.dp(this@MainActivity, 10),
                Ui.dp(this@MainActivity, 11), Ui.dp(this@MainActivity, 10))
            contentDescription = "Toggle AI search"
        }
        bar.addView(aiToggle, LinearLayout.LayoutParams(-2, Ui.dp(this, 40)).apply {
            marginStart = Ui.dp(this@MainActivity, 8)
        })
        drawAiToggle()
        val settingsButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            setColorFilter(Ui.TEXT)
            contentDescription = "Settings"
            tooltipText = "Settings"
            background = Ui.states(
                Ui.shape(this@MainActivity, Ui.SURFACE_2, 22, Ui.ACCENT),
                Ui.shape(this@MainActivity, Ui.SURFACE, 22),
            )
            val pad = Ui.dp(this@MainActivity, 10)
            setPadding(pad, pad, pad, pad)
            isFocusable = true
            isClickable = true
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            Ui.lift(this, 1.12f)
        }
        bar.addView(settingsButton, LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)).apply {
            marginStart = Ui.dp(this@MainActivity, 10)
        })
        barContainer.addView(bar, FrameLayout.LayoutParams(-1, -2))

        recent = Ui.column(this).apply {
            visibility = View.GONE
            setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 10),
                Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 10))
            background = Ui.shape(this@MainActivity, 0xE61A202B.toInt(), 18, 0x553EA6FF)
            elevation = Ui.dp(this@MainActivity, 18).toFloat()
            clipToOutline = true
            isFocusable = false
        }
        barContainer.addView(recent, FrameLayout.LayoutParams(-1, -2).apply {
            topMargin = Ui.dp(this@MainActivity, 62)
            marginStart = side
            marginEnd = side
        })
        page.addView(barContainer)

        contentArea = FrameLayout(this)
        page.addView(contentArea, LinearLayout.LayoutParams(-1, 0, 1f))
        home = Ui.column(this).apply { clipChildren = true }
        contentArea.addView(home, FrameLayout.LayoutParams(-1, -1))
        results = Ui.column(this)
        results.setPadding(side, 0, side, Ui.dp(this, 28))
        found = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            addView(results)
        }
        contentArea.addView(found, FrameLayout.LayoutParams(-1, -1))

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
        if (!television) {
            about.addView(heroButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@MainActivity, 10) })
        }

        val rows = Ui.column(this)
        if (wide) {
            home.addView(about, LinearLayout.LayoutParams(-1, 0, 0.9f))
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
        home.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(rows)
        }, LinearLayout.LayoutParams(-1, 0, if (wide) 1.1f else 1f).apply { topMargin = Ui.dp(this@MainActivity, 8) })

        continuePage = Ui.column(this).apply {
            setPadding(side, Ui.dp(this@MainActivity, 18), side, Ui.dp(this@MainActivity, 28))
        }
        val continueScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            addView(continuePage)
        }
        contentArea.addView(continueScroll, FrameLayout.LayoutParams(-1, -1))
        myListPage = Ui.column(this).apply {
            setPadding(side, Ui.dp(this@MainActivity, 18), side, Ui.dp(this@MainActivity, 28))
        }
        val myListScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            addView(myListPage)
        }
        contentArea.addView(myListScroll, FrameLayout.LayoutParams(-1, -1))

        tabBar = Ui.line(this).apply {
            setPadding(side, Ui.dp(this@MainActivity, 8), side, Ui.dp(this@MainActivity, 8))
            setBackgroundColor(Ui.SURFACE)
        }
        listOf("Home", "Continue Watching", "My List").forEach { tab ->
            val button = Ui.pill(this, tab, selected = tab == "Home") { selectTab(tab) }
            button.textSize = if (wide) 14f else 12f
            tabButtons[tab] = button
            tabBar.addView(button, LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1f).apply {
                marginStart = Ui.dp(this@MainActivity, 4)
                marginEnd = Ui.dp(this@MainActivity, 4)
            })
        }
        page.addView(tabBar, LinearLayout.LayoutParams(-1, -2))
        activeTab = Settings.get(this, "main_tab").takeIf {
            it in listOf("Home", "Continue Watching", "My List")
        } ?: "Home"
        setContentView(root)
        selectTab(activeTab, persist = false)
        heroTitle.text = "Browse films and shows"
        heroText.text = "Search or browse while the catalogue loads."
        heroButton.visibility = View.GONE

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = changed()
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        input.setOnEditorActionListener { _, _, _ ->
            submitSearch()
            false // lets the keyboard close
        }
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            root.post {
                if (isInside(newFocus, input) || isInside(newFocus, recent)) showRecent()
                else hideRecent()
            }
        }
        // on a touch screen the box must not open the keyboard by itself
        if (television) {
            // An empty/blocked catalogue must never leave the remote without a target.
            input.requestFocus()
        } else {
            root.isFocusableInTouchMode = true
            root.requestFocus()
        }
    }

    private val television: Boolean
        get() = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION

    private val query: String get() = input.text.toString().trim()

    /** Search history is shown as a floating, filterable dropdown below the field. */
    private fun showRecent() {
        val words = query
        val list = Settings.recentSearches(this).filter {
            words.isEmpty() || it.contains(words, ignoreCase = true)
        }
        val wanted = list.isNotEmpty() && (input.hasFocus() || recent.hasFocus())
        if (!wanted) {
            hideRecent()
            return
        }
        // Preserve focus while the TV remote moves through the dropdown rows.
        if (recent.visibility == View.VISIBLE && recent.hasFocus()) return
        recent.removeAllViews()
        val heading = Ui.line(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 2),
                Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 8))
        }
        heading.addView(Ui.text(this, "RECENT SEARCHES", 10f, Ui.DIM, bold = true),
            LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(Ui.text(this, "Clear history", 10f, Ui.ACCENT, bold = true).apply {
            isFocusable = true
            isClickable = true
            contentDescription = "Clear all recent searches"
            setPadding(Ui.dp(this@MainActivity, 8), Ui.dp(this@MainActivity, 5),
                Ui.dp(this@MainActivity, 5), Ui.dp(this@MainActivity, 5))
            setOnClickListener {
                Settings.clearSearches(this@MainActivity)
                hideRecent()
            }
        })
        recent.addView(heading)
        list.forEachIndexed { index, words ->
            val item = Ui.line(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                background = Ui.states(
                    Ui.shape(this@MainActivity, 0xCCFFFFFF.toInt(), 11),
                    Ui.shape(this@MainActivity, 0x223EA6FF, 11),
                )
                setPadding(Ui.dp(this@MainActivity, 10), Ui.dp(this@MainActivity, 11),
                    Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 11))
                setOnClickListener {
                    input.requestFocus()
                    input.setText(words)
                    input.setSelection(words.length)
                }
                Ui.lift(this, 1.015f)
            }
            item.addView(Ui.text(this, "↻", 18f, Ui.DIM, bold = true))
            item.addView(Ui.text(this, words, 14f, Ui.TEXT, lines = 1).apply {
                setPadding(Ui.dp(this@MainActivity, 12), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            item.addView(Ui.text(this, "×", 18f, Ui.DIM, bold = true).apply {
                isFocusable = true
                isClickable = true
                contentDescription = "Remove $words from recent searches"
                setPadding(Ui.dp(this@MainActivity, 10), 0, Ui.dp(this@MainActivity, 3), 0)
                setOnClickListener {
                    input.requestFocus()
                    Settings.removeSearch(this@MainActivity, words)
                    showRecent()
                }
            })
            recent.addView(item, LinearLayout.LayoutParams(-1, -2).apply {
                if (index > 0) topMargin = Ui.dp(this@MainActivity, 3)
            })
        }
        if (recent.visibility != View.VISIBLE) {
            recent.alpha = 0f
            recent.translationY = Ui.dp(this, -5).toFloat()
            recent.visibility = View.VISIBLE
            recent.animate().alpha(1f).translationY(0f).setDuration(140).start()
        }
    }

    private fun hideRecent() {
        recent.animate().cancel()
        recent.visibility = View.GONE
    }

    private fun isInside(view: View?, ancestor: View): Boolean {
        var current = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun rootView(): View? =
        window.decorView.findViewById<FrameLayout>(android.R.id.content)?.getChildAt(0)

    private fun insideBounds(view: View, x: Float, y: Float): Boolean {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return x >= location[0] && x <= location[0] + view.width &&
            y >= location[1] && y <= location[1] + view.height
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.action == android.view.MotionEvent.ACTION_DOWN &&
            ::input.isInitialized && ::recent.isInitialized &&
            !insideBounds(input, event.rawX, event.rawY) &&
            !insideBounds(recent, event.rawX, event.rawY)
        ) {
            hideRecent()
            input.clearFocus()
            rootView()?.requestFocus()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun drawAiToggle() {
        val enabled = Settings.on(this, "ai_search")
        aiToggle.text = if (enabled) "AI ON" else "AI OFF"
        aiToggle.setTextColor(if (enabled) Ui.INK else Ui.DIM)
        aiToggle.background = Ui.states(
            Ui.shape(this, 0xFFFFFFFF.toInt(), 22),
            Ui.shape(this, if (enabled) Ui.ACCENT else Ui.SURFACE_2, 22,
                if (enabled) Ui.ACCENT else 0),
        )
    }

    private fun looksLikeLink(value: String): Boolean =
        value.startsWith("http://", true) || value.startsWith("https://", true)

    private fun submitSearch() {
        val words = query
        if (words.isEmpty()) return
        handler.removeCallbacksAndMessages(null)
        if (looksLikeLink(words)) {
            val uri = android.net.Uri.parse(words)
            if ((uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !uri.host.isNullOrBlank()) {
                RecentLinks.add(this, words)
                hideRecent()
                startActivity(Intent(this, PlayerActivity::class.java).setData(uri))
            } else {
                note("Enter a valid HTTP or HTTPS stream link.")
            }
            return
        }
        Settings.addSearch(this, words)
        hideRecent()
        search(words)
    }

    private fun searching(on: Boolean) {
        found.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            home.visibility = View.GONE
            contentArea.getChildAt(2).visibility = View.GONE
            contentArea.getChildAt(3).visibility = View.GONE
        } else {
            selectTab(activeTab, persist = false)
        }
    }

    private fun selectTab(tab: String, persist: Boolean = true) {
        activeTab = tab
        if (persist) Settings.set(this, "main_tab", tab)
        home.visibility = if (tab == "Home") View.VISIBLE else View.GONE
        contentArea.getChildAt(2).visibility = if (tab == "Continue Watching") View.VISIBLE else View.GONE
        contentArea.getChildAt(3).visibility = if (tab == "My List") View.VISIBLE else View.GONE
        found.visibility = View.GONE
        tabButtons.forEach { (name, button) ->
            val selected = name == tab
            button.background = Ui.states(
                Ui.shape(this, 0xFFFFFFFF.toInt(), 24),
                Ui.shape(this, if (selected) 0xFF3A4356.toInt() else Ui.SURFACE_2, 24,
                    if (selected) Ui.ACCENT else 0)
            )
            button.setTextColor(if (selected) Ui.INK else Ui.TEXT)
        }
        if (::continuePage.isInitialized && tab == "Continue Watching") renderContinueTab()
        if (::myListPage.isInitialized && tab == "My List") renderMyListTab()
    }

    private fun note(message: String) {
        results.removeAllViews()
        results.addView(Ui.space(this, Ui.text(this, message, 14f, Ui.DIM), top = 16))
    }

    private fun changed() {
        handler.removeCallbacksAndMessages(null)
        sequence++
        pendingSearch?.cancel(true)
        val words = query
        showRecent()
        if (words.isEmpty()) {
            searching(false)
            results.removeAllViews()
            return
        }
        if (looksLikeLink(words)) {
            searching(true)
            note("Press Enter to play this link.")
            return
        }
        searching(true)
        note(if (words.length >= 2) "Searching titles, plot keywords and cast…" else "Enter at least two characters.")
        if (words.length >= 2) handler.postDelayed({ search(words) }, 300)
    }

    private fun search(words: String) {
        if (words.isEmpty()) return
        val mine = ++sequence
        searching(true)
        note("Searching…")
        pendingSearch?.cancel(true)
        pendingSearch = Api.loadSearch(this, words) { reply ->
            if (mine != sequence || isDestroyed) return@loadSearch
            val titles = reply.getOrElse {
                note("Search providers unavailable. Try again.")
                results.addView(Ui.pill(this, "Retry search") { search(words) })
                return@loadSearch
            }
            if (titles.isEmpty()) return@loadSearch note("No matches. Try a plot theme, subject or cast member.")
            Ui.grid(this, results, titles) {
                Settings.addSearch(this, it.name)
                Ui.open(this, it)
            }
            if (Api.languageUnchecked(words, titles)) {
                results.addView(Ui.space(this, Ui.text(this,
                    "TMDB can't be reached, so these aren't filtered by language.", 13f, Ui.DIM), top = 12), 0)
            }
        }
    }

    /** Back leaves the search before it leaves the app. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (query.isEmpty()) {
            if (activeTab != "Home") {
                selectTab("Home")
                return
            }
            @Suppress("DEPRECATION")
            return super.onBackPressed()
        }
        input.setText("")
        input.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (::aiToggle.isInitialized) drawAiToggle()
        val key = Settings.get(this, "tmdb_api_key")
        personal()
        if (key != loadedFor) {
            if (loadedFor != null) Api.retryTmdb()
            loadedFor = key
            fill()
        } else if (key.isNotEmpty() && fallback && !Api.tmdbDown) {
            fill()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        pendingSearch?.cancel(true)
        sequence++
        filling++
        super.onDestroy()
    }

    private fun show(t: Title, note: String = "") {
        hero = t
        heroButton.visibility = View.VISIBLE
        heroTitle.text = t.name
        Ui.chips(this, heroAbout, listOf(note, t.year, if (t.tv) "Series" else "Film"))
        heroText.text = t.overview
        // Home's backdrop is intentionally not tied to the Continue Watching or focused card.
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
        val resume = Library.continueWatching(this).filterNot { Library.isHomeDismissed(this, it) }
        if (resume.isNotEmpty()) {
            val cards = shelf(watching, "Continue watching")
            for (w in resume) {
                val where = if (w.title.tv) "S%02dE%02d".format(w.season, w.episode) else "Film"
                val left = ((w.duration - w.position) / 60_000).coerceAtLeast(0)
                val state = if (w.finished) "$where · next episode" else "$where · $left min left"
                val cardPair = Ui.card(this, w.title.backdrop ?: w.title.poster,
                    if (w.title.tv) "${w.title.name} · $where" else w.title.name, state, 192, 108,
                    size = "w500", progress = w.progress, onFocus = { show(w.title, where) }) { Ui.open(this, w.title) }
                val card = cardPair.first
                val art = card.getChildAt(0) as? FrameLayout
                val dismiss = Ui.text(this, "×", 20f, Ui.TEXT, bold = true).apply {
                    gravity = android.view.Gravity.CENTER
                    background = Ui.shape(this@MainActivity, 0xCC11151D.toInt(), 18)
                    isFocusable = true; isClickable = true
                    contentDescription = "Dismiss continue watching card"
                    setPadding(Ui.dp(this@MainActivity, 7), 0, Ui.dp(this@MainActivity, 7), 0)
                    setOnClickListener { Library.dismissHome(this@MainActivity, w); personal() }
                }
                art?.addView(dismiss, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.END).apply {
                    topMargin = Ui.dp(this@MainActivity, 5); marginEnd = Ui.dp(this@MainActivity, 5)
                })
                card.setOnLongClickListener { showWatchActions(this, w.title, w.season, w.episode, w.episodeName) { personal() }; true }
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
        if (::continuePage.isInitialized) renderContinueTab()
        if (::myListPage.isInitialized) renderMyListTab()
    }

    private fun section(into: LinearLayout, heading: String) {
        into.addView(Ui.text(this, heading, 18f, bold = true).apply {
            setPadding(0, Ui.dp(this@MainActivity, 18), 0, Ui.dp(this@MainActivity, 8))
        })
    }

    private fun renderContinueTab() {
        continuePage.removeAllViews()
        val active = Library.continueWatching(this)
        val movies = active.filterNot { it.title.tv }
        val shows = active.filter { it.title.tv }
            .distinctBy { "tv:${it.title.id}" }
        section(continuePage, "Movies")
        addWatchedGrid(continuePage, movies, permanentDismiss = true)
        section(continuePage, "TV Shows")
        addWatchedGrid(continuePage, shows, permanentDismiss = true)
        if (movies.isEmpty() && shows.isEmpty()) {
            continuePage.addView(Ui.text(this, "Nothing in progress right now.", 14f, Ui.DIM))
        }
    }

    private fun addWatchedGrid(into: LinearLayout, items: List<Watched>, permanentDismiss: Boolean) {
        if (items.isEmpty()) {
            into.addView(Ui.text(this, "Nothing here yet.", 13f, Ui.DIM))
            return
        }
        val room = resources.configuration.screenWidthDp - if (Ui.wide(this)) 96 else 32
        val across = maxOf(2, (room + 14) / 190)
        items.chunked(across).forEach { group ->
            val row = Ui.line(this).apply { gravity = android.view.Gravity.TOP }
            group.forEach { w ->
                val where = if (w.title.tv) "S%02dE%02d".format(w.season, w.episode) else "Movie"
                val remaining = ((w.duration - w.position) / 60_000).coerceAtLeast(0)
                val detail = if (w.finished) "$where · next episode" else "$where · $remaining min left"
                val (card, _) = Ui.card(this, w.title.backdrop ?: w.title.poster,
                    w.title.name, detail, 164, 92, size = "w500", progress = w.progress,
                    onFocus = { show(w.title, where) }) { Ui.open(this, w.title) }
                val art = card.getChildAt(0) as? FrameLayout
                val dismiss = Ui.text(this, "×", 20f, Ui.TEXT, bold = true).apply {
                    gravity = android.view.Gravity.CENTER
                    background = Ui.shape(this@MainActivity, 0xCC11151D.toInt(), 18)
                    isFocusable = true
                    isClickable = true
                    contentDescription = "Dismiss from Continue Watching"
                    setPadding(Ui.dp(this@MainActivity, 7), 0, Ui.dp(this@MainActivity, 7), 0)
                    setOnClickListener {
                        if (permanentDismiss) Library.dismissContinue(this@MainActivity, w.title)
                        personal()
                    }
                }
                art?.addView(dismiss, FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.TOP or android.view.Gravity.END).apply {
                    topMargin = Ui.dp(this@MainActivity, 5)
                    marginEnd = Ui.dp(this@MainActivity, 5)
                })
                card.setOnLongClickListener {
                    showWatchActions(this, w.title, w.season, w.episode, w.episodeName) { personal() }
                    true
                }
                row.addView(card)
            }
            into.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = Ui.dp(this@MainActivity, 8)
            })
        }
    }

    private fun renderMyListTab() {
        myListPage.removeAllViews()
        val saved = Library.myList(this)
        val movies = saved.filterNot { it.tv }
        val shows = saved.filter { it.tv }
        section(myListPage, "Movies")
        addTitleGrid(myListPage, movies)
        section(myListPage, "TV Shows")
        addTitleGrid(myListPage, shows)
        if (saved.isEmpty()) myListPage.addView(Ui.text(this, "Your list is empty. Add titles from their details page.", 14f, Ui.DIM))
    }

    private fun addTitleGrid(into: LinearLayout, titles: List<Title>) {
        if (titles.isEmpty()) {
            into.addView(Ui.text(this, "Nothing here yet.", 13f, Ui.DIM))
            return
        }
        val room = resources.configuration.screenWidthDp - if (Ui.wide(this)) 96 else 32
        val across = maxOf(2, (room + 14) / 122)
        titles.chunked(across).forEach { group ->
            val row = Ui.line(this).apply { gravity = android.view.Gravity.TOP }
            group.forEach { t ->
                val card = Ui.titleCard(this, t, onFocus = { show(t) })
                card.setOnLongClickListener {
                    showWatchActions(this, t, changed = { personal() })
                    true
                }
                row.addView(card)
            }
            into.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = Ui.dp(this@MainActivity, 12)
            })
        }
    }

    private fun first(rows: LinearLayout) {
        val strip = rows.getChildAt(1) as? android.widget.HorizontalScrollView ?: return
        (strip.getChildAt(0) as LinearLayout).getChildAt(0)?.requestFocus()
    }

    private fun fill() {
        val round = ++filling
        shelves.removeAllViews()
        shelves.addView(message("Loading catalogue… Search and Settings are available."))
        if (television && currentFocus == null) input.requestFocus()
        // No TMDB key is required for Cinemeta. Do not wait for a needless probe.
        if (Settings.get(this, "tmdb_api_key").isEmpty() || Api.tmdbDown) {
            fill(round, fallback = true)
            return
        }
        Api.load({ Api.checkTmdb(this) }) { reply ->
            if (round != filling || isDestroyed) return@load
            fill(round, fallback = !reply.getOrDefault(false))
        }
    }

    private fun message(text: String) = Ui.text(this, text, 13f, Ui.DIM).apply {
        setPadding(Ui.side(this@MainActivity), Ui.dp(this@MainActivity, 10), Ui.side(this@MainActivity), 0)
    }

    private fun fill(round: Int, fallback: Boolean) {
        this.fallback = fallback
        shelves.removeAllViews()
        if (fallback) {
            shelves.addView(message("Using Cinemeta catalogue · TMDB unavailable or not configured."))
            shelves.addView(Ui.space(this, Ui.pill(this, "Retry catalogue") {
                if (television) input.requestFocus()
                Api.retryTmdb()
                fill()
            }, start = 24, top = 6))
        }
        val lists = if (fallback) Cinemeta.rows() else listOf(
            Triple("Trending films", "/trending/movie/week", false),
            Triple("Trending shows", "/trending/tv/week", true),
            Triple("Popular films", "/movie/popular", false),
            Triple("Popular shows", "/tv/popular", true),
            Triple("Top rated films", "/movie/top_rated", false),
            Triple("Top rated shows", "/tv/top_rated", true),
        )
        lists.forEach { (name, path, tv) ->
            val box = Ui.column(this)
            shelves.addView(box)
            val cards = shelf(box, name)
            Api.load({ Api.list(this, path, tv) }) { reply ->
                if (round != filling || isDestroyed) return@load
                val titles = reply.getOrElse {
                    // it answered the check and then stopped: start again from Cinemeta
                    if (!fallback) {
                        // Switch once, even for HTTP refusals or malformed responses.
                        // Invalidate outstanding callbacks from the failed set of rows.
                        fill(++filling, fallback = true)
                        return@load
                    }
                    cards.addView(Ui.text(this, "Catalogue unavailable. Retry above.", 13f, Ui.DIM))
                    return@load
                }
                for (t in titles) cards.addView(Ui.titleCard(this, t, onFocus = { show(t) }))
                if (titles.isEmpty()) cards.addView(Ui.text(this, "No titles listed.", 13f, Ui.DIM))
                if (hero == null && titles.isNotEmpty()) show(titles.first())
                // Never move focus away from Search or Settings as an async row arrives.
                if (television && currentFocus == null) input.requestFocus()
            }
        }
    }
}
