package com.prochak.mediahub

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.URL
import java.util.concurrent.Executors

/** The app's look: colours, buttons, cards and pictures, for remote and touch. */
object Ui {
    const val BG = 0xFF0A0C10.toInt()
    const val SURFACE = 0xFF161A23.toInt()
    const val SURFACE_2 = 0xFF242A36.toInt()
    const val ACCENT = 0xFF3EA6FF.toInt()
    const val TEXT = 0xFFF3F5F9.toInt()
    const val DIM = 0xFFA3ADBD.toInt()
    const val INK = 0xFF0B0E13.toInt()

    fun dp(context: Context, v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun wide(context: Context) = context.resources.configuration.screenWidthDp >= 700

    /** Space kept clear at the sides; TVs crop the very edge of the picture. */
    fun side(context: Context) = dp(context, if (wide(context)) 48 else 16)

    fun column(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    fun line(context: Context) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    fun text(context: Context, value: String, size: Float, colour: Int = TEXT, bold: Boolean = false,
             lines: Int = 0) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(colour)
        includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        if (lines > 0) {
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    fun space(context: Context, view: View, top: Int = 0, start: Int = 0, end: Int = 0, bottom: Int = 0): View {
        val p = view.layoutParams as? ViewGroup.MarginLayoutParams ?: LinearLayout.LayoutParams(-2, -2)
        p.setMargins(dp(context, start), dp(context, top), dp(context, end), dp(context, bottom))
        view.layoutParams = p
        return view
    }

    fun shape(context: Context, colour: Int, radius: Int = 12, stroke: Int = 0) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = dp(context, radius).toFloat()
        if (stroke != 0) setStroke(dp(context, 2), stroke)
    }

    fun states(focused: Drawable, normal: Drawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(android.R.attr.state_pressed), focused)
        addState(intArrayOf(), normal)
    }

    /** Grows a little while the remote is on it. */
    fun lift(view: View, scale: Float = 1.06f, onFocus: (() -> Unit)? = null) {
        view.setOnFocusChangeListener { v, focused ->
            v.animate().scaleX(if (focused) scale else 1f).scaleY(if (focused) scale else 1f).setDuration(120).start()
            v.elevation = if (focused) dp(v.context, 8).toFloat() else 0f
            if (focused) onFocus?.invoke()
        }
    }

    /** A rounded button: white when focused. `selected` marks the chosen tab. */
    fun pill(context: Context, label: String, primary: Boolean = false, selected: Boolean = false,
             onClick: () -> Unit): TextView {
        val view = text(context, label, 14f, TEXT, bold = true, lines = 1)
        val normal = when {
            primary -> ACCENT
            selected -> 0xFF3A4356.toInt()
            else -> SURFACE_2
        }
        view.background = states(shape(context, Color.WHITE, 24), shape(context, normal, 24, if (selected) ACCENT else 0))
        view.setTextColor(
            android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                intArrayOf(INK, INK, if (primary) INK else TEXT),
            ),
        )
        view.gravity = Gravity.CENTER
        view.setPadding(dp(context, 18), dp(context, 10), dp(context, 18), dp(context, 10))
        view.isFocusable = true
        view.isClickable = true
        view.setOnClickListener { onClick() }
        lift(view)
        return view
    }

    /** A small label such as "4K" or "IMDb ★ 8.1". */
    fun chip(context: Context, label: String, colour: Int = TEXT, fill: Int = SURFACE_2): TextView =
        text(context, label, 12f, colour, bold = true, lines = 1).apply {
            background = shape(context, fill, 6)
            setPadding(dp(context, 8), dp(context, 5), dp(context, 8), dp(context, 5))
        }

    fun chips(context: Context, into: LinearLayout, labels: List<String>) {
        into.removeAllViews()
        for (label in labels.filter { it.isNotEmpty() }) {
            val colour = when {
                label.startsWith("IMDb") -> 0xFFF5C518.toInt()
                label.startsWith("RT") -> 0xFFFF7A66.toInt()
                label.startsWith("TMDB") -> 0xFF5FD0C5.toInt()
                label == "DV" || label.startsWith("HDR") -> ACCENT
                else -> TEXT
            }
            into.addView(space(context, chip(context, label, colour), end = 8))
        }
    }

    /** Ratings as separate chips; the label is "IMDb ★ 8.7   RT 83%". */
    fun ratingChips(context: Context, into: LinearLayout, label: String) = chips(context, into, label.split("   "))

    fun field(context: Context, hintText: String, type: Int) = EditText(context).apply {
        hint = hintText
        setHintTextColor(0xFF6E788A.toInt())
        setTextColor(TEXT)
        textSize = 16f
        inputType = type
        background = states(shape(context, SURFACE_2, 12, ACCENT), shape(context, SURFACE, 12, SURFACE_2))
        setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
    }

    /** A scrolling page with a heading; add to the returned column. */
    fun page(activity: Activity, heading: String, subheading: String = ""): LinearLayout {
        val root = column(activity)
        root.setPadding(side(activity), dp(activity, 28), side(activity), dp(activity, 28))
        root.addView(pill(activity, "← Back") { activity.finish() }.apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(activity, 14) }
        })
        root.addView(text(activity, heading, 28f, bold = true))
        if (subheading.isNotEmpty()) root.addView(space(activity, text(activity, subheading, 14f, DIM), top = 6))
        activity.setContentView(ScrollView(activity).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            fitsSystemWindows = true
            addView(root)
        })
        return root
    }

    fun rounded(view: View, radius: Int) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) =
                outline.setRoundRect(0, 0, v.width, v.height, dp(v.context, radius).toFloat())
        }
        view.clipToOutline = true
    }

    /** A thin bar showing how far something has been watched. */
    fun progressBar(context: Context, progress: Float) = LinearLayout(context).apply {
        setBackgroundColor(0x66FFFFFF)
        weightSum = 1f
        addView(View(context).apply { setBackgroundColor(ACCENT) }, LinearLayout.LayoutParams(0, -1, progress))
    }

    /** A picture with a focus frame and, optionally, a progress bar. */
    fun art(context: Context, path: String?, size: String, fallback: String, progress: Float = 0f): FrameLayout {
        val box = FrameLayout(context)
        box.background = shape(context, SURFACE, 10)
        box.addView(text(context, fallback, 13f, DIM, lines = 3).apply {
            gravity = Gravity.CENTER
            setPadding(dp(context, 8), 0, dp(context, 8), 0)
        }, FrameLayout.LayoutParams(-1, -1))
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(image, FrameLayout.LayoutParams(-1, -1))
        load(image, path, size)
        if (progress > 0f) {
            box.addView(progressBar(context, progress), FrameLayout.LayoutParams(-1, dp(context, 4), Gravity.BOTTOM))
        }
        rounded(box, 10)
        box.foreground = states(shape(context, Color.TRANSPARENT, 10, Color.WHITE), shape(context, Color.TRANSPARENT, 10))
        return box
    }

    /** A poster or still with a caption under it. The caption view is returned for ratings. */
    fun card(context: Context, path: String?, name: String, detail: String, width: Int, height: Int,
             size: String = "w342", progress: Float = 0f, onFocus: (() -> Unit)? = null,
             onClick: () -> Unit): Pair<LinearLayout, TextView> {
        val card = column(context)
        val picture = art(context, path, size, name, progress)
        picture.isDuplicateParentStateEnabled = true
        card.addView(picture, LinearLayout.LayoutParams(dp(context, width), dp(context, height)))
        card.addView(space(context, text(context, name, 13f, TEXT, lines = 1), top = 8),
            LinearLayout.LayoutParams(dp(context, width), -2).apply { topMargin = dp(context, 8) })
        val under = text(context, detail, 11f, DIM, lines = 1)
        card.addView(under, LinearLayout.LayoutParams(dp(context, width), -2).apply { topMargin = dp(context, 3) })
        card.isFocusable = true
        card.isClickable = true
        card.setOnClickListener { onClick() }
        lift(card, onFocus = onFocus)
        card.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(context, 14) }
        return card to under
    }

    /** A film or show as a poster card; its ratings and watch progress fill in as they arrive. */
    fun titleCard(context: Context, t: Title, width: Int = 108, onFocus: (() -> Unit)? = null,
                  onClick: () -> Unit = { open(context, t) }): View {
        val about = listOf(t.year, if (t.tv) "Series" else "").filter { it.isNotEmpty() }.joinToString(" · ")
        val (card, under) = card(context, t.poster, t.name, about, width, width * 3 / 2,
            onFocus = onFocus, onClick = onClick)

        // Films use their own history entry. A series poster represents the most
        // recently watched episode, while episode cards continue to show per-episode progress.
        val watched = if (t.tv) {
            Library.history(context).firstOrNull { it.title.tv && it.title.id == t.id && it.duration > 0L && it.position > 0L }
        } else {
            Library.progress(context, t, -1, -1)?.takeIf { it.duration > 0L && it.position > 0L }
        }
        if (watched != null) {
            val percent = (watched.progress * 100).toInt()
            val progressLabel = if (t.tv) "S%02dE%02d · %d%% watched".format(watched.season, watched.episode, percent)
                else "$percent% watched"
            under.text = listOf(progressLabel, about).filter { it.isNotEmpty() }.joinToString(" · ")
            val picture = card.getChildAt(0) as? FrameLayout
            picture?.let {
                val label = if (t.tv) {
                    "S%02dE%02d · %d%%".format(watched.season, watched.episode, percent)
                } else {
                    "$percent% watched"
                }
                val tag = text(context, label, 10f, Color.WHITE, bold = true, lines = 1).apply {
                    background = shape(context, 0xCC0A0C10.toInt(), 5)
                    setPadding(dp(context, 6), dp(context, 4), dp(context, 6), dp(context, 4))
                }
                it.addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                    leftMargin = dp(context, 6)
                    bottomMargin = dp(context, 10)
                })
                it.addView(progressBar(context, watched.progress),
                    FrameLayout.LayoutParams(-1, dp(context, 4), Gravity.BOTTOM))
            }
        }
        if (Library.isMarkedWatched(context, t)) {
            val picture = card.getChildAt(0) as? FrameLayout
            picture?.addView(text(context, "✓", 15f, Color.WHITE, bold = true).apply {
                background = shape(context, 0xCC16834A.toInt(), 16)
                gravity = Gravity.CENTER
                setPadding(dp(context, 6), dp(context, 4), dp(context, 6), dp(context, 4))
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                topMargin = dp(context, 6); marginEnd = dp(context, 6)
            })
        }
        card.setOnLongClickListener {
            showWatchActions(context, t)
            true
        }
        Ratings.title(context, t.tv, t.id) {
            val first = it.label(t.rating).split("   ").first()
            val progressLabel = watched?.let {
                val percent = (it.progress * 100).toInt()
                if (t.tv) "S%02dE%02d · %d%% watched".format(it.season, it.episode, percent) else "$percent% watched"
            }
            under.text = listOf(first, t.year, progressLabel).filter { s -> !s.isNullOrEmpty() }.joinToString(" · ")
        }
        return card
    }

    /** A sideways-scrolling strip; add cards to the returned line. */
    fun strip(context: Context, into: LinearLayout): LinearLayout {
        val cards = line(context)
        cards.gravity = Gravity.TOP
        // room for the focused card to grow
        cards.setPadding(side(context), dp(context, 8), side(context), dp(context, 8))
        into.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            isFocusable = false
            addView(cards)
        }, LinearLayout.LayoutParams(-1, -2))
        return cards
    }

    /** A grid of title cards, as many across as fit. */
    fun grid(context: Context, into: LinearLayout, titles: List<Title>, onClick: (Title) -> Unit) {
        into.removeAllViews()
        val room = context.resources.configuration.screenWidthDp - if (wide(context)) 96 else 32
        val across = maxOf(2, (room + 14) / 122)
        for (group in titles.chunked(across)) {
            val row = line(context).apply { gravity = Gravity.TOP }
            for (t in group) row.addView(titleCard(context, t) { onClick(t) })
            into.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 16) })
        }
    }

    /** The details page of a film or show. */
    fun open(context: Context, t: Title) {
        context.startActivity(Intent(context, DetailsActivity::class.java).putTitle(t))
    }

    fun screen(activity: Activity): Screen {
        @Suppress("DEPRECATION")
        val types = activity.windowManager.defaultDisplay.hdrCapabilities?.supportedHdrTypes ?: intArrayOf()
        return Screen(types.isNotEmpty(), Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in types)
    }

    private val pictures = object : LruCache<String, Bitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    /** Screenshot tests supply pictures here instead of downloading them. */
    var fakeImage: ((String) -> Bitmap)? = null

    /** Pictures have their own threads, so a slow picture host can't hold up anything else. */
    private val downloads = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    /** Shows a picture (a TMDB path or a full link) once it has downloaded, unless the view moved on. */
    fun load(view: ImageView, path: String?, size: String) {
        val key = if (path == null) null else size + path
        view.tag = key
        view.setImageDrawable(null)
        if (key == null) return
        fakeImage?.let { view.setImageBitmap(it(key)); return }
        pictures.get(key)?.let { view.setImageBitmap(it); return }
        val link = if (path!!.startsWith("http")) path
        // where TMDB is blocked its picture host usually is too
        else if (Api.tmdbDown) return else "https://image.tmdb.org/t/p/$size$path"
        downloads.execute {
            val result = runCatching {
                val c = URL(link).openConnection()
                c.connectTimeout = 5_000
                c.readTimeout = 10_000
                c.getInputStream().use { BitmapFactory.decodeStream(it) }
            }
            main.post {
                result.getOrNull()?.let {
                    pictures.put(key!!, it)
                    if (view.tag == key) view.setImageBitmap(it)
                }
            }
        }
    }

    /** A full-screen picture behind a page, darkened so text stays readable. */
    fun backdrop(context: Context, into: FrameLayout): ImageView {
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        into.addView(image, FrameLayout.LayoutParams(-1, -1))
        fun fade(direction: GradientDrawable.Orientation, vararg colours: Int) = View(context).apply {
            background = GradientDrawable(direction, colours)
        }
        into.addView(fade(GradientDrawable.Orientation.LEFT_RIGHT, 0xF20A0C10.toInt(), 0xB00A0C10.toInt(), 0x300A0C10))
        into.addView(fade(GradientDrawable.Orientation.BOTTOM_TOP, BG, 0xD00A0C10.toInt(), 0x200A0C10))
        return image
    }
}
