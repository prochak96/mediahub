package com.prochak.mediahub

import android.content.Context
import android.view.FocusFinder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** The X-Ray list beside the playing picture: cast, trivia and information. */
class XRayPanel(context: Context, private val onClose: () -> Unit) : LinearLayout(context) {
    private val heading = Ui.text(context, "", 18f, bold = true, lines = 1)
    private val subheading = Ui.text(context, "", 12f, Ui.DIM, lines = 1)
    private val tabs = Ui.line(context)
    private val list = Ui.column(context)
    private val scroll = ScrollView(context)
    private val names = listOf("Cast", "Trivia", "Info")

    private var key = ""
    private var tv = false
    private var id = 0
    private var season = -1
    private var episode = -1
    private var data: Result<XRayInfo>? = null
    private var trivia: Result<Trivia>? = null
    private var tab = 0
    private var person: Person? = null

    val isOpen: Boolean get() = visibility == View.VISIBLE

    /**
     * Shares the screen with the player: beside it when wider than tall, else under it.
     * `stage` holds the video and everything drawn over it, and takes what is left.
     */
    fun dock(stage: View, width: Int, height: Int) {
        val wide = width >= height
        val across = if (wide) minOf(Ui.dp(context, 380), width * 2 / 5) else -1
        val down = if (wide) -1 else height * 3 / 5
        layoutParams = FrameLayout.LayoutParams(across, down, if (wide) Gravity.END else Gravity.BOTTOM)
        stage.layoutParams = FrameLayout.LayoutParams(-1, -1).apply {
            rightMargin = if (isOpen && wide) across else 0
            bottomMargin = if (isOpen && !wide) down else 0
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(0xF5101319.toInt())
        isClickable = true
        val pad = Ui.dp(context, 16)
        setPadding(pad, pad, pad, pad)
        val top = Ui.line(context)
        val titles = Ui.column(context)
        titles.addView(heading)
        titles.addView(subheading)
        top.addView(titles, LayoutParams(0, -2, 1f))
        top.addView(Ui.pill(context, "✕") { onClose() }.apply { contentDescription = "Close" })
        addView(top)
        addView(tabs, LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 10) })
        scroll.isVerticalScrollBarEnabled = false
        list.setPadding(Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4))
        scroll.addView(list)
        addView(scroll, LayoutParams(-1, 0, 1f).apply { topMargin = Ui.dp(context, 8) })
        visibility = View.GONE
    }

    /** The remote stays inside the panel while it is open. */
    override fun focusSearch(focused: View?, direction: Int): View? =
        FocusFinder.getInstance().findNextFocus(this as ViewGroup, focused, direction) ?: focused

    fun open(tv: Boolean, id: Int, season: Int, episode: Int) {
        visibility = View.VISIBLE
        val wanted = "$tv $id $season $episode"
        if (wanted != key || data?.isFailure == true) {
            key = wanted
            this.tv = tv
            this.id = id
            this.season = season
            this.episode = episode
            data = null
            trivia = null
            tab = 0
            heading.text = "X-Ray"
            subheading.text = ""
            Api.load({ XRay.load(context, tv, id, season, episode) }) {
                if (key != wanted) return@load
                data = it
                it.onSuccess { info ->
                    heading.text = info.heading
                    subheading.text = info.subheading
                }
                draw()
            }
        }
        person = null
        draw()
    }

    fun close() {
        visibility = View.GONE
    }

    /** True if Back was used up: a person's page goes back to the list. */
    fun back(): Boolean {
        if (person == null) return false
        person = null
        draw()
        return true
    }

    fun show(index: Int) {
        tab = index
        person = null
        draw()
    }

    private fun draw() {
        tabs.removeAllViews()
        names.forEachIndexed { i, name ->
            val view = Ui.pill(context, name, selected = i == tab) { show(i) }
            tabs.addView(Ui.space(context, view, end = 8))
        }
        list.removeAllViews()
        scroll.scrollTo(0, 0)
        tabs.getChildAt(tab).requestFocus()
        val loaded = data ?: return note("Loading…")
        val info = loaded.getOrElse { return note(it.message ?: "Could not load") }
        when (tab) {
            0 -> cast(info)
            1 -> trivia(info)
            else -> about(info)
        }
    }

    private fun note(message: String) {
        list.addView(Ui.text(context, message, 14f, Ui.DIM).apply { setPadding(0, Ui.dp(context, 8), 0, 0) })
    }

    /** A block that the remote can stop on, which is also how long lists scroll. */
    private fun block(view: View, onClick: (() -> Unit)? = null) {
        view.isFocusable = true
        view.background = Ui.states(
            Ui.shape(context, Ui.SURFACE_2, 12, Ui.ACCENT),
            Ui.shape(context, Ui.SURFACE, 12),
        )
        if (onClick != null) view.setOnClickListener { onClick() }
        list.addView(view, LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 8) })
    }

    private fun paragraph(value: String, onClick: (() -> Unit)? = null) {
        val view = Ui.text(context, value, 14f)
        view.setLineSpacing(0f, 1.2f)
        val pad = Ui.dp(context, 12)
        view.setPadding(pad, pad, pad, pad)
        block(view, onClick)
        // the background reset the padding
        view.setPadding(pad, pad, pad, pad)
    }

    private fun photo(path: String?, width: Int, height: Int) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = Ui.shape(context, Ui.SURFACE_2, 8)
        Ui.rounded(this, 8)
        Ui.load(this, path, "w185")
        layoutParams = LayoutParams(Ui.dp(context, width), Ui.dp(context, height))
    }

    private fun cast(info: XRayInfo) {
        if (info.cast.isEmpty()) return note("No cast listed for this one.")
        for (p in info.cast) {
            val row = Ui.line(context)
            row.addView(photo(p.photo, 48, 64))
            val words = Ui.column(context)
            words.addView(Ui.text(context, p.name, 15f, bold = true, lines = 1))
            if (p.character.isNotEmpty()) words.addView(Ui.text(context, p.character, 13f, Ui.DIM, lines = 2))
            row.addView(words, LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(context, 12) })
            block(row) {
                person = p
                showPerson(p)
            }
            val pad = Ui.dp(context, 8)
            row.setPadding(pad, pad, pad, pad)
        }
    }

    private fun showPerson(p: Person) {
        list.removeAllViews()
        scroll.scrollTo(0, 0)
        tabs.getChildAt(tab).requestFocus()
        note("Loading…")
        Api.load({ XRay.bio(context, p.id) }) { reply ->
            if (person?.id != p.id) return@load
            list.removeAllViews()
            val bio = reply.getOrElse { return@load note(it.message ?: "Could not load") }
            paragraph("‹  Back to the cast") { back() }
            list.getChildAt(0).requestFocus()
            val top = Ui.line(context)
            top.addView(photo(bio.photo, 80, 112))
            val words = Ui.column(context)
            words.addView(Ui.text(context, bio.name, 17f, bold = true))
            if (bio.born.isNotEmpty()) words.addView(Ui.text(context, bio.born, 12f, Ui.DIM))
            top.addView(words, LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(context, 12) })
            list.addView(top, LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 12) })
            if (bio.text.isNotEmpty()) paragraph(bio.text)
            if (bio.known.isNotEmpty()) {
                list.addView(Ui.text(context, "Known for", 15f, bold = true),
                    LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 14) })
                for ((title, role) in bio.known) {
                    val line = "${title.name} (${title.year})" + if (role.isEmpty()) "" else "  as $role"
                    paragraph(line) { Ui.open(context, title) }
                }
            }
        }
    }

    private fun trivia(info: XRayInfo) {
        val loaded = trivia
        if (loaded == null) {
            note("Looking on Wikipedia…")
            val wanted = key
            Api.load({ XRay.trivia(info, tv) }) {
                if (key != wanted) return@load
                trivia = it
                if (isOpen && tab == 1 && person == null) draw()
            }
            return
        }
        val found = loaded.getOrElse { return note(it.message ?: "Could not load") }
        if (found.facts.isEmpty()) return note("No trivia found.")
        for (fact in found.facts) paragraph(fact)
        note("Wikipedia: ${found.source} (CC BY-SA)")
    }

    private fun about(info: XRayInfo) {
        val chips = Ui.line(context)
        list.addView(chips, LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 4) })
        val wanted = key
        Ratings.title(context, tv, id) { show ->
            if (key != wanted) return@title
            if (!tv) return@title Ui.chips(context, chips, show.label(info.rating).split("   "))
            // this episode's rating first, then the show's
            Ratings.season(context, id, season) season@{ found ->
                if (key != wanted) return@season
                val here = Scores.rating(found[episode], info.rating)?.let { "$it episode" }
                val whole = show.label(0.0).split("   ").filter { it.isNotEmpty() }.map { "$it show" }
                Ui.chips(context, chips, listOfNotNull(here) + whole)
            }
        }
        if (info.overview.isNotEmpty()) paragraph(info.overview)
        for (fact in info.facts) paragraph(fact)
    }
}
