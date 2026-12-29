@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView

/**
 * What the player adds on top of playback: skip buttons, the "Up next" card and
 * More Like This. Only for titles opened from the app's screens; a pasted link
 * has none of it.
 */
class PlayerExtras(
    private val activity: Activity, private val view: PlayerView, root: FrameLayout,
    private val controls: PlayerControls, private val beforeNext: () -> Unit,
) {
    private class Next(val season: Int, val episode: Episode, val stream: Stream)

    var segments: List<Segment> = emptyList()
        private set
    private var asked = false
    private var next: Next? = null
    private var looked = false
    private var wanted = false
    private var dismissedCard = false
    private var hidden: Segment? = null
    private val skipped = HashSet<Segment>()
    private var generation = 0

    private val skip = Ui.pill(activity, "Skip") { skipCurrent() }
    private val playNow = Ui.pill(activity, "▶  Play now", primary = true) { playNext() }
    private val cancel = Ui.pill(activity, "Don't play") { dismiss() }
    private val upNext = Ui.text(activity, "", 15f, bold = true, lines = 2)
    private val card = Ui.column(activity).apply {
        background = Ui.shape(activity, 0xF2161A23.toInt(), 16)
        setPadding(Ui.dp(activity, 20), Ui.dp(activity, 16), Ui.dp(activity, 20), Ui.dp(activity, 16))
        addView(upNext, LinearLayout.LayoutParams(Ui.dp(activity, 280), -2))
        addView(Ui.line(activity).apply {
            addView(Ui.space(activity, playNow, end = 10))
            addView(cancel)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(activity, 14) })
    }

    private val intent: Intent get() = activity.intent
    private val id get() = intent.getIntExtra("id", 0)
    private val season get() = intent.getIntExtra("season", -1).takeIf { it >= 0 }
    private val episode get() = intent.getIntExtra("episode", -1).takeIf { it >= 0 }

    init {
        fun corner() = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(Ui.dp(activity, 32), Ui.dp(activity, 32), Ui.side(activity), Ui.dp(activity, 130))
        }
        root.addView(skip, corner())
        root.addView(card, corner())
        skip.visibility = View.GONE
        card.visibility = View.GONE
    }

    /** Once the controls close, OK goes back to whatever is still on screen. */
    fun controlsHidden() {
        if (card.visibility == View.VISIBLE) playNow.requestFocus()
        else if (skip.visibility == View.VISIBLE) skip.requestFocus()
        else view.requestFocus()
    }

    /** A new file: forget everything about the last one. */
    fun reset() {
        generation++
        segments = emptyList()
        asked = false
        next = null
        looked = false
        wanted = false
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
        if (appearing && !controls.visible) focus.requestFocus()
    }

    private fun hide(box: View) {
        if (box.visibility != View.VISIBLE) return
        val had = box.hasFocus()
        box.visibility = View.GONE
        if (had) view.requestFocus()
    }

    private val focused: Boolean get() = skip.hasFocus() || card.hasFocus()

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
        }) {
            if (mine != generation) return@load
            next = it.getOrNull()
            if (wanted) {
                wanted = false
                if (next != null) playNext()
                else {
                    looked = false
                    android.widget.Toast.makeText(activity, "No cached link for a next episode", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** From the Next episode button: looks the episode up first if need be. */
    fun nextNow() {
        if (next != null) return playNext()
        wanted = true
        if (!looked) findNext()
        android.widget.Toast.makeText(activity, "Finding the next episode…", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun playNext() {
        val ready = next ?: return
        val player = view.player ?: return
        beforeNext()
        intent.data = Uri.parse(ready.stream.url)
        intent.putExtra("season", ready.season)
            .putExtra("episode", ready.episode.number)
            .putExtra("episodeName", ready.episode.name)
            .putExtra("episodeRating", ready.episode.rating)
            .putExtra("file", ready.stream.file)
        reset()
        player.setMediaItem(MediaItem.fromUri(ready.stream.url))
        player.prepare()
        player.playWhenReady = true
    }

    fun openSimilar() {
        val title = intent.title().copy(tv = season != null)
        activity.startActivity(Intent(activity, SimilarActivity::class.java).putTitle(title))
    }
}
