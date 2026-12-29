@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView

/**
 * What the player adds on top of playback: skip buttons, the "Up next" card and
 * the More Like This button. Only for titles opened from search; a pasted link
 * has none of it.
 */
class PlayerExtras(private val activity: Activity, private val view: PlayerView, root: FrameLayout) {
    private class Next(val season: Int, val episode: Episode, val stream: Stream)

    private var segments: List<Segment> = emptyList()
    private var asked = false
    private var next: Next? = null
    private var looked = false
    private var dismissedCard = false
    private var hidden: Segment? = null
    private val skipped = HashSet<Segment>()
    private var generation = 0

    private val skip = button("Skip") { skipCurrent() }
    private val playNow = button("Play now") { playNext() }
    private val cancel = button("Don't play") { dismiss() }
    private val upNext = TextView(activity).apply { setTextColor(-1); textSize = 16f }
    private val card = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xE0101218.toInt())
        setPadding(32, 24, 32, 24)
        addView(upNext)
        addView(LinearLayout(activity).apply { addView(playNow); addView(cancel) })
    }
    private val more = button("More like this") { openSimilar() }

    private val intent: Intent get() = activity.intent
    private val id get() = intent.getIntExtra("id", 0)
    private val season get() = intent.getIntExtra("season", -1).takeIf { it >= 0 }
    private val episode get() = intent.getIntExtra("episode", -1).takeIf { it >= 0 }

    init {
        fun corner(gravity: Int, bottom: Int) = FrameLayout.LayoutParams(-2, -2, gravity).apply {
            setMargins(Ui.dp(activity, 32), Ui.dp(activity, 32), Ui.dp(activity, 32), Ui.dp(activity, bottom))
        }
        root.addView(skip, corner(Gravity.BOTTOM or Gravity.END, 120))
        root.addView(card, corner(Gravity.BOTTOM or Gravity.END, 120))
        root.addView(more, corner(Gravity.TOP or Gravity.END, 32))
        skip.visibility = View.GONE
        card.visibility = View.GONE
        more.visibility = View.GONE
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener {
            more.visibility = if (id != 0) it else View.GONE
            // once the controls close, OK goes back to whatever is still on screen
            if (it != View.VISIBLE) {
                if (card.visibility == View.VISIBLE) playNow.requestFocus()
                else if (skip.visibility == View.VISIBLE) skip.requestFocus()
            }
        })
    }

    private fun button(label: String, onClick: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        isFocusableInTouchMode = false
        setTextColor(-1)
        background = android.graphics.drawable.StateListDrawable().apply {
            fun shape(colour: Int) = android.graphics.drawable.GradientDrawable().apply {
                setColor(colour)
                cornerRadius = Ui.dp(activity, 8).toFloat()
            }
            addState(intArrayOf(android.R.attr.state_focused), shape(0xFF0088B8.toInt()))
            addState(intArrayOf(android.R.attr.state_pressed), shape(0xFF0088B8.toInt()))
            addState(intArrayOf(), shape(0xC0303642.toInt()))
        }
        setPadding(Ui.dp(activity, 20), 0, Ui.dp(activity, 20), 0)
        setOnClickListener { onClick() }
    }

    /** A new file: forget everything about the last one. */
    fun reset() {
        generation++
        segments = emptyList()
        asked = false
        next = null
        looked = false
        dismissedCard = false
        hidden = null
        skipped.clear()
        hide(skip)
        hide(card)
    }

    /** Called twice a second while the player is open. */
    fun tick(player: Player) {
        if (id == 0) return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        val position = player.currentPosition
        val buttons = Settings.on(activity, "skipsegments")
        val auto = Settings.on(activity, "autoskip")
        val autonext = Settings.on(activity, "autonext") && episode != null

        if (!asked && (buttons || auto || autonext)) {
            asked = true
            val mine = generation
            val (title, s, e) = Triple(id, season, episode)
            Api.load({ Api.segments(activity, title, s, e, duration) }) {
                if (mine == generation) segments = it.getOrDefault(emptyList())
            }
        }

        val current = segments.firstOrNull { it.contains(position) }
        if (current != null && auto && (current.kind == "intro" || current.kind == "recap") && skipped.add(current)) {
            skipTo(player, current)
            return
        }

        // look for the next episode in good time, so it is ready when the card is due
        val at = Playback.upNextAt(duration, segments)
        if (autonext && !looked && position > minOf(duration * 7 / 10, at - 120_000)) findNext()

        val ready = next
        val due = autonext && ready != null && !dismissedCard && duration > 60_000 && position >= at
        if (due) {
            val left = ((duration - position) / 1000).coerceAtLeast(0)
            upNext.text = "Up next in ${left}s\nS%02dE%02d · %s".format(
                ready!!.season, ready.episode.number, ready.episode.name,
            )
            hide(skip)
            show(card, playNow)
            if (player.playbackState == Player.STATE_ENDED) playNext()
            return
        }
        hide(card)

        if (current != null && buttons && current != hidden) {
            skip.text = current.button
            show(skip, skip)
        } else {
            hide(skip)
        }
    }

    private fun show(box: View, focus: View) {
        val appearing = box.visibility != View.VISIBLE
        box.visibility = View.VISIBLE
        // take the remote's OK press, unless the playback controls are in use
        if (appearing && !view.isControllerFullyVisible) focus.requestFocus()
    }

    private fun hide(box: View) {
        if (box.visibility != View.VISIBLE) return
        val had = box.hasFocus()
        box.visibility = View.GONE
        if (had) view.requestFocus()
    }

    private val focused: Boolean get() = skip.hasFocus() || card.hasFocus() || more.hasFocus()

    /** Down, with the controls hidden, opens More Like This from the remote. */
    fun down(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN || view.isControllerFullyVisible || id == 0) return false
        if (event.action == KeyEvent.ACTION_UP) openSimilar()
        return true
    }

    /** True when the key belongs to one of these buttons rather than the player. */
    fun handles(event: KeyEvent): Boolean {
        if (!focused) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> true
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> card.hasFocus()
            else -> false
        }
    }

    /** Back closes the card or button first. */
    fun dismiss(): Boolean {
        if (card.visibility == View.VISIBLE) {
            dismissedCard = true
            hide(card)
            return true
        }
        if (skip.visibility == View.VISIBLE) {
            hidden = segments.firstOrNull { it.button == skip.text.toString() }
            hide(skip)
            return true
        }
        return false
    }

    private fun skipCurrent() {
        val player = view.player ?: return
        val current = segments.firstOrNull { it.contains(player.currentPosition) } ?: return
        hide(skip)
        // skipping the closing credits goes straight to the next episode, if there is one
        if (current.kind == "credits" && next != null && Settings.on(activity, "autonext") &&
            (current.end == null || current.end > player.duration - 30_000)
        ) playNext() else skipTo(player, current)
    }

    private fun skipTo(player: Player, segment: Segment) = player.seekTo(segment.end ?: player.duration)

    private fun findNext() {
        looked = true
        val mine = generation
        val show = id
        val s = season ?: return
        val e = episode ?: return
        val name = intent.getStringExtra("name") ?: ""
        val language = intent.getStringExtra("language") ?: "en"
        val source = intent.getIntExtra("source", 0)
        val url = intent.data.toString()
        val file = intent.getStringExtra("file") ?: ""
        val screen = Ui.screen(activity)
        Api.load({
            Api.nextEpisode(activity, show, s, e)?.let { (season, episode) ->
                val stream = Streams.streamId(Api.imdbId(activity, true, show), season, episode.number)
                // the same add-on as the one playing now
                val found = if (source == 1) Api.aioStreams(activity, "series", stream)
                else Api.torrentio(activity, "series", stream)
                Playback.closest(Streams.collect(found, language, name, screen), url, file)
                    ?.let { Next(season, episode, it) }
            }
        }) { if (mine == generation) next = it.getOrNull() }
    }

    private fun playNext() {
        val ready = next ?: return
        val player = view.player ?: return
        intent.data = Uri.parse(ready.stream.url)
        intent.putExtra("season", ready.season)
            .putExtra("episode", ready.episode.number)
            .putExtra("file", ready.stream.file)
        reset()
        player.setMediaItem(MediaItem.fromUri(ready.stream.url))
        player.prepare()
        player.playWhenReady = true
    }

    private fun openSimilar() {
        activity.startActivity(
            Intent(activity, SimilarActivity::class.java).putExtra("id", id)
                .putExtra("tv", season != null)
                .putExtra("name", intent.getStringExtra("name")),
        )
    }
}
