@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.media3.common.C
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
    private val startNext: () -> Unit,
) {
    private class Next(val season: Int, val episode: Episode)

    var segments: List<Segment> = emptyList()
        private set
    /** While a side panel has the remote, nothing here may take it. */
    var panelOpen = false
    private var asked = false
    private var next: Next? = null
    private var stream: Stream? = null
    private var looked = false
    /** The Next episode button was pressed: the card stays until answered. */
    private var asking = false
    /** Play was pressed before a link had been found. */
    private var wanted = false
    private var due = false
    private var dismissedCard = false
    private var hidden: Segment? = null
    private val skipped = HashSet<Segment>()
    private var generation = 0

    private val skip = Ui.pill(activity, "Skip") { skipCurrent() }
    private val playNow = Ui.pill(activity, "▶  Play", primary = true) { choosePlay() }
    private val cancel = Ui.pill(activity, "Cancel") { dismiss() }
    private val countdown = Ui.text(activity, "", 12f, Ui.DIM, bold = true, lines = 1)
    private val upNext = Ui.text(activity, "", 15f, bold = true, lines = 2)
    private val thumbnail = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = Ui.shape(activity, Ui.SURFACE_2, 10)
        Ui.rounded(this, 10)
    }
    private val card = Ui.column(activity).apply {
        background = Ui.shape(activity, 0xF2161A23.toInt(), 16)
        val pad = Ui.dp(activity, 14)
        setPadding(pad, pad, pad, pad)
        addView(thumbnail, LinearLayout.LayoutParams(Ui.dp(activity, 260), Ui.dp(activity, 146)))
        addView(countdown, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(activity, 10) })
        addView(upNext, LinearLayout.LayoutParams(Ui.dp(activity, 260), -2).apply { topMargin = Ui.dp(activity, 4) })
        addView(Ui.line(activity).apply {
            addView(Ui.space(activity, playNow, end = 10))
            addView(cancel)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(activity, 12) })
    }

    private val intent: Intent get() = activity.intent
    private val id get() = intent.getIntExtra("id", 0)
    private val season get() = intent.getIntExtra("season", -1).takeIf { it >= 0 }
    private val episode get() = intent.getIntExtra("episode", -1).takeIf { it >= 0 }

    init {
        fun corner() = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(Ui.dp(activity, 32), Ui.dp(activity, 12), Ui.side(activity), Ui.dp(activity, 40))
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
        stream = null
        looked = false
        asking = false
        wanted = false
        due = false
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
        due = autonext && ready != null && stream != null && !dismissedCard && duration > 60_000 && position >= at
        if (asking && ready != null) {
            showCard("Next episode", ready)
            return
        }
        if (due) {
            val left = ((duration - position) / 1000).coerceAtLeast(0)
            showCard("Up next in ${left}s", ready!!)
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

    private fun showCard(heading: String, ready: Next) {
        countdown.text = if (wanted) "Finding a link…" else heading
        val words = "S%02dE%02d · %s".format(ready.season, ready.episode.number, ready.episode.name)
        if (upNext.text.toString() != words) upNext.text = words
        val picture = ready.episode.still ?: intent.getStringExtra("backdrop")
        if (thumbnail.tag != picture?.let { "w500$it" }) Ui.load(thumbnail, picture, "w500")
        hide(skip)
        show(card, playNow)
    }

    private fun show(box: View, focus: View) {
        val appearing = box.visibility != View.VISIBLE
        box.visibility = View.VISIBLE
        // take the remote's OK press, unless the playback controls are in use
        if (appearing && !controls.visible && !panelOpen) focus.requestFocus()
    }

    private fun hide(box: View) {
        if (box.visibility != View.VISIBLE) return
        val had = box.hasFocus()
        box.visibility = View.GONE
        if (had && !panelOpen) view.requestFocus()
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
            // cancelling the automatic card stops the countdown for this episode
            if (due) dismissedCard = true
            asking = false
            wanted = false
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
        if (current.kind == "credits" && stream != null && !dismissedCard && Settings.on(activity, "autonext") &&
            (current.end == null || current.end > player.duration - 30_000)
        ) playNext() else skipTo(player, current)
    }

    private fun skipTo(player: Player, segment: Segment) = player.seekTo(segment.end ?: player.duration)

    private fun toast(message: String) =
        android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_LONG).show()

    /** Which episode comes next, then a link for it. */
    private fun findNext() {
        looked = true
        val mine = generation
        val show = id
        val s = season ?: return
        val e = episode ?: return
        Api.load({ Api.nextEpisode(activity, show, s, e) }) { reply ->
            if (mine != generation) return@load
            val found = reply.getOrNull()
            if (found == null) {
                if (asking) toast(if (reply.isSuccess) "There is no next episode yet" else "Could not look up the next episode")
                asking = false
                looked = false
                return@load
            }
            val ready = Next(found.first, found.second)
            next = ready
            if (asking) showAsked(ready)
            findStream(ready)
        }
    }

    private fun findStream(ready: Next) {
        val mine = generation
        val show = id
        val name = intent.getStringExtra("name") ?: ""
        val language = intent.getStringExtra("language") ?: "en"
        val source = intent.getIntExtra("source", 0)
        val url = intent.data.toString()
        val file = intent.getStringExtra("file") ?: ""
        val screen = Ui.screen(activity)
        Api.load({
            val wantedId = Streams.streamId(Api.imdbId(activity, true, show), ready.season, ready.episode.number)
            // the same add-on as the one playing now
            fun addon() = Streams.collect(
                if (source == 1) Api.aioStreams(activity, "series", wantedId)
                else Api.torrentio(activity, "series", wantedId),
                language, name, screen,
            )
            // playing from the library: stay there if it has the next one too
            val own = if (source != 2) emptyList() else Streams.fromLibrary(
                Api.torboxLibrary(activity), name, intent.getStringExtra("year") ?: "",
                ready.season, ready.episode.number, language, screen, Settings.get(activity, "torbox_key"),
            )
            Playback.closest(own.ifEmpty { addon() }, url, file)
        }) {
            if (mine != generation) return@load
            stream = it.getOrNull()
            if (wanted && stream != null) playNext()
            else if (wanted) {
                toast("No cached link for the next episode")
                dismiss()
            }
            // with no link there is nothing to offer automatically
        }
    }

    private fun showAsked(ready: Next) {
        showCard("Next episode", ready)
        controls.hide()
        playNow.requestFocus()
    }

    /** From the Next episode button: shows which episode it is, and waits for an answer. */
    fun nextNow() {
        asking = true
        dismissedCard = false
        val ready = next
        if (ready != null) {
            showAsked(ready)
            // an earlier search may have failed
            if (stream == null) findStream(ready)
        } else {
            toast("Finding the next episode…")
            if (!looked) findNext()
        }
    }

    private fun choosePlay() {
        if (stream != null) return playNext()
        wanted = true
        countdown.text = "Finding a link…"
        next?.let { findStream(it) }
    }

    private fun playNext() {
        val ready = next ?: return
        val link = stream ?: return
        view.player ?: return
        // saves the place in this episode, before the details change
        beforeNext()
        intent.data = Uri.parse(link.url)
        intent.putExtra("season", ready.season)
            .putExtra("episode", ready.episode.number)
            .putExtra("episodeName", ready.episode.name)
            .putExtra("episodeRating", ready.episode.rating)
            .putExtra("file", link.file)
        reset()
        startNext()
    }

    fun openSimilar() {
        val title = intent.title().copy(tv = season != null)
        activity.startActivity(Intent(activity, SimilarActivity::class.java).putTitle(title))
    }
}
