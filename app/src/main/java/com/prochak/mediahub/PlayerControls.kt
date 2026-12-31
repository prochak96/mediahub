package com.prochak.mediahub

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** What the controls ask of the player. */
interface PlayerActions {
    fun playPause()
    fun seekTo(position: Long)
    fun seekBy(amount: Long)
    fun audio()
    fun subtitles()
    fun speed()
    fun picture()
    fun nextEpisode()
    fun similar()
    fun xray()
    fun info()
    fun back()
    fun fullscreen()
    fun visibility(visible: Boolean)
}

/** Position, buffered part and skip segments; left and right seek from a remote. */
class SeekBarView(context: Context, private val actions: PlayerActions) : View(context) {
    var duration = 0L
    var position = 0L
    var buffered = 0L
    var segments: List<Segment> = emptyList()
    private var dragging: Long? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = true
        contentDescription = "Seek bar"
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        val d = resources.displayMetrics.density
        val thick = (if (isFocused || dragging != null) 7 else 4) * d
        val top = (height - thick) / 2
        val left = 9 * d
        val length = width - 2 * left
        fun x(time: Long) = left + if (duration > 0) length * (time.toFloat() / duration).coerceIn(0f, 1f) else 0f
        fun bar(from: Float, to: Float, colour: Int) {
            paint.color = colour
            canvas.drawRoundRect(from, top, to, top + thick, thick / 2, thick / 2, paint)
        }
        val now = dragging ?: position
        bar(left, left + length, 0x55FFFFFF)
        bar(left, x(buffered), 0x66FFFFFF)
        bar(left, x(now), Ui.ACCENT)
        // intro, recap, credits and preview are marked on the bar
        for (s in segments) bar(x(s.start), x(s.end ?: duration), 0xFFF5C518.toInt())
        paint.color = Color.WHITE
        canvas.drawCircle(x(now), height / 2f, (if (isFocused || dragging != null) 9 else 6) * d, paint)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // holding the key moves faster and faster
        val step = 10_000L * (1 + event.repeatCount / 5)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> actions.seekBy(-step)
            KeyEvent.KEYCODE_DPAD_RIGHT -> actions.seekBy(step)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> actions.playPause()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (duration <= 0) return false
        val edge = 9 * resources.displayMetrics.density
        val at = (duration * ((event.x - edge) / (width - 2 * edge)).coerceIn(0f, 1f)).toLong()
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                dragging = at
            }
            MotionEvent.ACTION_UP -> {
                dragging = null
                position = at
                actions.seekTo(at)
            }
            else -> dragging = null
        }
        invalidate()
        return true
    }
}

/** A play triangle or two pause bars. */
private class PlayIcon(private val size: Int) : Drawable() {
    var playing = false
        set(value) {
            field = value
            invalidateSelf()
        }
    var colour = Color.WHITE
        set(value) {
            field = value
            invalidateSelf()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        paint.color = colour
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val h = size / 2f
        if (playing) {
            canvas.drawRect(cx - h * 0.75f, cy - h, cx - h * 0.2f, cy + h, paint)
            canvas.drawRect(cx + h * 0.2f, cy - h, cx + h * 0.75f, cy + h, paint)
        } else {
            val path = Path().apply {
                moveTo(cx - h * 0.6f, cy - h)
                lineTo(cx + h, cy)
                lineTo(cx - h * 0.6f, cy + h)
                close()
            }
            canvas.drawPath(path, paint)
        }
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** The on-screen controls of the player, and the list for picking tracks or speed. */
class PlayerControls(context: Context, private val actions: PlayerActions) : FrameLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private val hideLater = Runnable { if (playing) hide() }
    private var playing = false

    private val overlay = FrameLayout(context)
    private val heading = Ui.text(context, "", 20f, bold = true, lines = 1)
    private val subheading = Ui.text(context, "", 13f, Ui.DIM, lines = 1)
    private val elapsed = Ui.text(context, "0:00", 13f)
    private val total = Ui.text(context, "0:00", 13f, Ui.DIM)
    private val spinner = ProgressBar(context)
    val seek = SeekBarView(context, actions)

    private val icon = PlayIcon(Ui.dp(context, 26))
    private val play = round(64) { actions.playPause() }
    private val next: View
    private val similar: View
    private val xray: View
    /** Says what the icon under the remote does. */
    private val caption = Ui.text(context, "", 12f, Ui.DIM, lines = 1)

    private val panel = Ui.column(context)
    private var panelOpener: View? = null

    val visible: Boolean get() = overlay.visibility == View.VISIBLE
    val choosing: Boolean get() = panel.visibility == View.VISIBLE

    init {
        clipChildren = false
        val side = Ui.side(context)
        fun fade(direction: GradientDrawable.Orientation) = View(context).apply {
            background = GradientDrawable(direction, intArrayOf(0xE6000000.toInt(), 0))
        }
        overlay.addView(fade(GradientDrawable.Orientation.TOP_BOTTOM), LayoutParams(-1, Ui.dp(context, 120), Gravity.TOP))
        overlay.addView(fade(GradientDrawable.Orientation.BOTTOM_TOP), LayoutParams(-1, Ui.dp(context, 190), Gravity.BOTTOM))

        val top = Ui.line(context)
        top.setPadding(side, Ui.dp(context, 24), side, 0)
        top.addView(iconButton(R.drawable.ic_back, "Back") { actions.back() },
            LinearLayout.LayoutParams(Ui.dp(context, 48), Ui.dp(context, 48)))
        val names = Ui.column(context)
        names.addView(heading)
        names.addView(Ui.space(context, subheading, top = 4))
        top.addView(names, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(context, 16) })
        overlay.addView(top, LayoutParams(-1, -2, Gravity.TOP))

        val middle = Ui.line(context)
        middle.gravity = Gravity.CENTER
        val rewind = round(52) { actions.seekBy(-10_000) }.apply { text = "−10" }
        val forward = round(52) { actions.seekBy(10_000) }.apply { text = "+10" }
        play.foreground = icon
        play.contentDescription = "Play or pause"
        val lifted = play.onFocusChangeListener
        play.setOnFocusChangeListener { v, focused ->
            icon.colour = if (focused) Ui.INK else Color.WHITE
            lifted?.onFocusChange(v, focused)
        }
        middle.addView(rewind, LinearLayout.LayoutParams(Ui.dp(context, 52), Ui.dp(context, 52)))
        middle.addView(play, LinearLayout.LayoutParams(Ui.dp(context, 64), Ui.dp(context, 64)).apply {
            marginStart = Ui.dp(context, 28)
            marginEnd = Ui.dp(context, 28)
        })
        middle.addView(forward, LinearLayout.LayoutParams(Ui.dp(context, 52), Ui.dp(context, 52)))
        overlay.addView(middle, LayoutParams(-1, -2, Gravity.CENTER))

        val bottom = Ui.column(context)
        bottom.setPadding(side, 0, side, Ui.dp(context, 20))
        val times = Ui.line(context)
        times.addView(elapsed)
        times.addView(seek, LinearLayout.LayoutParams(0, Ui.dp(context, 32), 1f).apply {
            marginStart = Ui.dp(context, 8)
            marginEnd = Ui.dp(context, 8)
        })
        times.addView(total)
        bottom.addView(times)
        val buttons = Ui.line(context)
        buttons.setPadding(Ui.dp(context, 4), Ui.dp(context, 6), Ui.dp(context, 4), Ui.dp(context, 4))
        fun button(icon: Int, label: String, action: () -> Unit): View {
            lateinit var view: View
            view = iconButton(icon, label) {
                panelOpener = view
                action()
            }
            buttons.addView(view, LinearLayout.LayoutParams(Ui.dp(context, 48), Ui.dp(context, 48)).apply {
                marginEnd = Ui.dp(context, 10)
            })
            return view
        }
        xray = button(R.drawable.ic_xray, "X-Ray") { actions.xray() }
        button(R.drawable.ic_audio, "Audio") { actions.audio() }
        button(R.drawable.ic_subtitles, "Subtitles") { actions.subtitles() }
        button(R.drawable.ic_speed, "Speed") { actions.speed() }
        button(R.drawable.ic_picture, "Picture size") { actions.picture() }
        next = button(R.drawable.ic_next, "Next episode") { actions.nextEpisode() }
        similar = button(R.drawable.ic_similar, "More like this") { actions.similar() }
        button(R.drawable.ic_info, "Video and audio info") { actions.info() }
        if (!Ui.wide(context)) {
            val full = Ui.text(context, "⛶", 25f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.states(Ui.shape(context, Color.WHITE, 24), Ui.shape(context, 0x99242A36.toInt(), 24))
                contentDescription = "Rotate to landscape fullscreen"
                isFocusable = true; isClickable = true
                setOnClickListener { actions.fullscreen() }
                Ui.lift(this, 1.12f)
            }
            buttons.addView(full, LinearLayout.LayoutParams(Ui.dp(context, 48), Ui.dp(context, 48)).apply {
                marginEnd = Ui.dp(context, 10)
            })
        }
        bottom.addView(caption.apply { setPadding(Ui.dp(context, 8), Ui.dp(context, 4), 0, 0) })
        bottom.addView(android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
            addView(buttons)
        })
        overlay.addView(bottom, LayoutParams(-1, -2, Gravity.BOTTOM))
        addView(overlay, LayoutParams(-1, -1))

        spinner.visibility = View.GONE
        addView(spinner, LayoutParams(Ui.dp(context, 44), Ui.dp(context, 44), Gravity.CENTER))

        panel.setPadding(Ui.dp(context, 20), Ui.dp(context, 24), Ui.dp(context, 20), Ui.dp(context, 24))
        panel.setBackgroundColor(0xF5161A23.toInt())
        panel.isClickable = true
        panel.clipChildren = true
        panel.visibility = View.GONE
        addView(panel, LayoutParams(Ui.dp(context, 320), -1, Gravity.END))

        overlay.visibility = View.GONE
        next.visibility = View.GONE
        similar.visibility = View.GONE
        xray.visibility = View.GONE
        // a touch outside the buttons puts them away
        overlay.setOnClickListener { hide() }
    }

    private fun iconButton(icon: Int, label: String, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        setColorFilter(Color.WHITE)
        background = Ui.states(
            Ui.shape(context, Color.WHITE, 24),
            Ui.shape(context, 0x99242A36.toInt(), 24),
        )
        val pad = Ui.dp(context, 12)
        setPadding(pad, pad, pad, pad)
        contentDescription = label
        // a long press names it on a phone
        tooltipText = label
        isFocusable = true
        isClickable = true
        setOnClickListener { onClick() }
        Ui.lift(this, 1.12f)
        val lifted = onFocusChangeListener
        setOnFocusChangeListener { v, focused ->
            setColorFilter(if (focused) Ui.INK else Color.WHITE)
            if (focused) caption.text = label else if (caption.text == label) caption.text = ""
            lifted?.onFocusChange(v, focused)
        }
    }

    private fun round(size: Int, onClick: () -> Unit) = Ui.pill(context, "", onClick = onClick).apply {
        background = Ui.states(
            Ui.shape(context, Color.WHITE, size / 2),
            Ui.shape(context, 0x99242A36.toInt(), size / 2),
        )
        setPadding(0, 0, 0, 0)
    }

    fun show(focusSeek: Boolean = false) {
        val appearing = !visible
        overlay.visibility = View.VISIBLE
        if (appearing) {
            actions.visibility(true)
            if (focusSeek) seek.requestFocus() else play.requestFocus()
        }
        keep()
    }

    fun hide() {
        if (!visible) return
        closeChoices()
        overlay.visibility = View.GONE
        handler.removeCallbacks(hideLater)
        actions.visibility(false)
    }

    /** Starts the countdown to hiding again. */
    fun keep() {
        handler.removeCallbacks(hideLater)
        if (!choosing) handler.postDelayed(hideLater, 5_000)
    }

    fun names(title: String, detail: String, episode: Boolean, known: Boolean) {
        heading.text = title
        subheading.text = detail
        next.visibility = if (episode) View.VISIBLE else View.GONE
        similar.visibility = if (known) View.VISIBLE else View.GONE
        xray.visibility = if (known) View.VISIBLE else View.GONE
    }

    fun update(position: Long, duration: Long, buffered: Long, isPlaying: Boolean, buffering: Boolean,
               segments: List<Segment>) {
        if (isPlaying != playing) {
            playing = isPlaying
            if (playing) keep()
        }
        icon.playing = isPlaying
        spinner.visibility = if (buffering) View.VISIBLE else View.GONE
        play.alpha = if (buffering) 0f else 1f
        if (!visible) return
        seek.position = position
        seek.duration = duration
        seek.buffered = buffered
        seek.segments = segments
        seek.invalidate()
        elapsed.text = time(position)
        total.text = time(duration)
    }

    private fun time(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    /** A list down the side: pick one. `selected` gets a tick. */
    fun choose(name: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        show()
        panel.removeAllViews()
        panel.addView(Ui.text(context, name, 18f, bold = true))
        val list = Ui.column(context)
        list.setPadding(Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8))
        options.forEachIndexed { i, option ->
            val row = Ui.pill(context, (if (i == selected) "✓  " else "     ") + option, selected = i == selected) {
                onPick(i)
                closeChoices()
            }
            row.gravity = Gravity.START
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 8) })
        }
        if (options.isEmpty()) list.addView(Ui.text(context, "Nothing to choose from in this file.", 14f, Ui.DIM))
        panel.addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.visibility = View.VISIBLE
        handler.removeCallbacks(hideLater)
        list.getChildAt(selected.coerceIn(0, maxOf(0, list.childCount - 1)))?.requestFocus()
    }

    fun closeChoices() {
        if (!choosing) return
        panel.visibility = View.GONE
        panelOpener?.requestFocus()
        keep()
    }
}
