package com.prochak.mediahub

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

fun Intent.putTitle(t: Title): Intent = putExtra("id", t.id).putExtra("tv", t.tv).putExtra("name", t.name)
    .putExtra("year", t.year).putExtra("rating", t.rating).putExtra("poster", t.poster)
    .putExtra("language", t.language).putExtra("backdrop", t.backdrop).putExtra("overview", t.overview)

fun Intent.title(): Title = Title(
    getIntExtra("id", 0), getBooleanExtra("tv", false), getStringExtra("name") ?: "",
    getStringExtra("year") ?: "", getDoubleExtra("rating", 0.0), getStringExtra("poster"),
    getStringExtra("language") ?: "en", getStringExtra("backdrop"), getStringExtra("overview") ?: "",
).also { Api.know(it) }

data class Watched(
    val title: Title, val season: Int, val episode: Int, val episodeName: String,
    val position: Long, val duration: Long,
) {
    val progress: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val finished: Boolean get() = progress >= 0.70f
    val started: Boolean get() = position > 60_000 && !finished
}

object Library {
    private fun prefs(context: Context) = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private fun read(context: Context, key: String): List<JSONObject> = runCatching {
        val a = JSONArray(prefs(context).getString(key, "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())
    private fun write(context: Context, key: String, list: List<JSONObject>) =
        prefs(context).edit().putString(key, JSONArray(list).toString()).apply()
    private fun json(t: Title) = JSONObject().put("id", t.id).put("tv", t.tv).put("name", t.name)
        .put("year", t.year).put("rating", t.rating).put("poster", t.poster ?: "")
        .put("language", t.language).put("backdrop", t.backdrop ?: "").put("overview", t.overview)
    private fun title(o: JSONObject) = Title(
        o.getInt("id"), o.getBoolean("tv"), o.optString("name"), o.optString("year"),
        o.optDouble("rating", 0.0), o.optString("poster").ifEmpty { null },
        o.optString("language", "en"), o.optString("backdrop").ifEmpty { null }, o.optString("overview"),
    ).also { Api.know(it) }
    private fun same(o: JSONObject, t: Title) = o.optInt("id") == t.id && o.optBoolean("tv") == t.tv
    private fun watched(o: JSONObject) = Watched(
        title(o), o.optInt("season", -1), o.optInt("episode", -1), o.optString("episodeName"),
        o.optLong("position"), o.optLong("duration"),
    )
    private fun key(t: Title, season: Int, episode: Int) = "${if (t.tv) "tv" else "movie"}:${t.id}:$season:$episode"
    private fun watchKey(o: JSONObject) = key(title(o), o.optInt("season", -1), o.optInt("episode", -1))

    fun history(context: Context): List<Watched> = read(context, "history").map { watched(it) }
    /** Keep each in-progress episode as its own card, not just the latest episode per show. */
    fun continueWatching(context: Context): List<Watched> = history(context)
        .filter {
            (it.started || (it.title.tv && it.finished)) &&
                !isMarkedWatched(context, it.title, it.season, it.episode) &&
                !isContinueDismissed(context, it.title)
        }
        .distinctBy { key(it.title, it.season, it.episode) }

    private fun titleKey(t: Title) = "${if (t.tv) "tv" else "movie"}:${t.id}"
    private fun episodeKey(w: Watched) = "${titleKey(w.title)}:${w.season}:${w.episode}"

    private fun dismissed(context: Context, key: String): Set<String> =
        prefs(context).getStringSet(key, emptySet())?.toSet() ?: emptySet()

    private fun setDismissed(context: Context, key: String, values: Set<String>) {
        prefs(context).edit().putStringSet(key, values).apply()
    }

    /** Hiding a Home card does not remove it from Continue Watching. */
    fun isHomeDismissed(context: Context, w: Watched): Boolean =
        episodeKey(w) in dismissed(context, "home_dismissed")

    fun dismissHome(context: Context, w: Watched) {
        setDismissed(context, "home_dismissed", dismissed(context, "home_dismissed") + episodeKey(w))
    }

    /** Continue Watching dismissal hides the entire film/show, but preserves its history. */
    fun isContinueDismissed(context: Context, t: Title): Boolean =
        titleKey(t) in dismissed(context, "continue_dismissed")

    fun dismissContinue(context: Context, t: Title) {
        setDismissed(context, "continue_dismissed", dismissed(context, "continue_dismissed") + titleKey(t))
    }

    /** Starting playback again clears both dismissal levels for that title. */
    private fun clearDismissals(context: Context, t: Title) {
        val prefix = titleKey(t)
        for (key in listOf("home_dismissed", "continue_dismissed")) {
            setDismissed(context, key, dismissed(context, key).filterNot {
                it == prefix || it.startsWith("$prefix:")
            }.toSet())
        }
    }

    fun progress(context: Context, t: Title, season: Int, episode: Int): Watched? = history(context)
        .firstOrNull { it.title.tv == t.tv && it.title.id == t.id && it.season == season && it.episode == episode }

    /** Persisted season episode counts let completion be derived even after restart. */
    fun setSeasonTotals(context: Context, t: Title, seasons: List<Season>) {
        if (!t.tv) return
        val totals = JSONObject()
        seasons.filter { it.number >= 0 && it.episodes > 0 }
            .forEach { totals.put(it.number.toString(), it.episodes) }
        prefs(context).edit().putString("season_totals:${t.id}", totals.toString()).apply()
    }

    fun isMarkedWatched(context: Context, t: Title, season: Int = -1, episode: Int = -1): Boolean {
        // Load persisted state once. In particular, a season-completion check can
        // inspect dozens of episodes without reparsing SharedPreferences each time.
        val entries = read(context, "watched")
        val history = read(context, "history")
        val totals = runCatching {
            JSONObject(prefs(context).getString("season_totals:${t.id}", "{}"))
                .optInt(season.toString(), 0)
        }.getOrDefault(0)
        return isMarkedWatched(entries, history, t, season, episode, totals)
    }

    private fun isMarkedWatched(
        entries: List<JSONObject>, history: List<JSONObject>, t: Title,
        season: Int, episode: Int, totals: Int,
    ): Boolean {
        val exact = key(t, season, episode)
        val marker = entries.firstOrNull { watchKey(it) == exact }
        // Explicit markers take precedence over playback progress.
        if (marker != null) {
            val marked = marker.optBoolean("watched", true)
            if (!marked && t.tv && season >= 0 && episode < 0 && totals > 0 &&
                (1..totals).all { isMarkedWatched(entries, history, t, season, it, totals) }) return true
            return marked
        }
        if (!t.tv) return false
        if (season >= 0 && episode >= 0) {
            val seasonMarker = entries.firstOrNull { watchKey(it) == key(t, season, -1) }
            if (seasonMarker != null) return seasonMarker.optBoolean("watched", true)
            val progress = history.firstOrNull {
                it.optInt("id") == t.id && it.optBoolean("tv") == t.tv &&
                    it.optInt("season", -1) == season && it.optInt("episode", -1) == episode
            }
            if ((progress?.let { watched(it).progress } ?: 0f) >= 0.70f) return true
        } else if (season >= 0 && totals > 0 &&
            (1..totals).all { isMarkedWatched(entries, history, t, season, it, totals) }) {
            return true
        }
        // A show-level marker covers all seasons/episodes unless an explicit override exists.
        val show = entries.firstOrNull { watchKey(it) == key(t, -1, -1) }
        return show?.optBoolean("watched", true) == true
    }

    /** A season action writes an explicit marker for every known episode, so old
     *  70% progress and previous episode-level marks cannot undo the season action. */
    private fun markSeason(context: Context, t: Title, season: Int, watched: Boolean) {
        val oldWatched = read(context, "watched")
        val oldHistory = read(context, "history")
        val episodeNumbers = linkedSetOf<Int>()
        val total = runCatching {
            JSONObject(prefs(context).getString("season_totals:${t.id}", "{}"))
                .optInt(season.toString(), 0)
        }.getOrDefault(0)
        for (number in 1..total) episodeNumbers.add(number)
        for (entry in oldWatched + oldHistory) {
            if (same(entry, t) && entry.optInt("season", -1) == season) {
                val number = entry.optInt("episode", -1)
                if (number > 0) episodeNumbers.add(number)
            }
        }
        val markers = episodeNumbers.map { number ->
            json(t).put("season", season).put("episode", number).put("watched", watched)
        }
        val seasonMarker = json(t).put("season", season).put("episode", -1).put("watched", watched)
        write(context, "watched", listOf(seasonMarker) + markers + oldWatched.filterNot {
            same(it, t) && it.optInt("season", -1) == season
        })
        write(context, "history", oldHistory.filterNot {
            same(it, t) && it.optInt("season", -1) == season
        })
    }

    fun markWatched(context: Context, t: Title, season: Int = -1, episode: Int = -1, name: String = "") {
        if (t.tv && season >= 0 && episode < 0) {
            markSeason(context, t, season, true)
            return
        }
        val entry = json(t).put("season", season).put("episode", episode)
            .put("episodeName", name).put("watched", true)
        val showLevel = t.tv && season < 0 && episode < 0
        val watched = read(context, "watched")
            .filterNot {
                if (showLevel) same(it, t) else watchKey(it) == key(t, season, episode)
            }
        write(context, "watched", listOf(entry) + watched)
        write(context, "history", read(context, "history").filterNot {
            if (showLevel) same(it, t) else watchKey(it) == key(t, season, episode)
        })
    }

    fun markUnwatched(context: Context, t: Title, season: Int = -1, episode: Int = -1) {
        if (t.tv && season >= 0 && episode < 0) {
            markSeason(context, t, season, false)
            return
        }
        val showLevel = t.tv && season < 0 && episode < 0
        val rest = read(context, "watched").filterNot {
            if (showLevel) same(it, t) else watchKey(it) == key(t, season, episode)
        }
        val override = json(t).put("season", season).put("episode", episode).put("watched", false)
        write(context, "watched", listOf(override) + rest)
        write(context, "history", read(context, "history").filterNot {
            if (showLevel) same(it, t)
            else watchKey(it) == key(t, season, episode)
        })
    }

    fun save(context: Context, w: Watched) {
        val k = key(w.title, w.season, w.episode)
        clearDismissals(context, w.title)
        // Keep the exact position/duration even after the 70% watched threshold is crossed.
        val entry = json(w.title).put("season", w.season).put("episode", w.episode)
            .put("episodeName", w.episodeName).put("position", w.position).put("duration", w.duration)
        val rest = read(context, "history").filterNot { watchKey(it) == k }
        write(context, "history", (listOf(entry) + rest).take(200))
        // Crossing 70% automatically marks an episode watched without discarding
        // its playback position/duration, including after a manual season-unwatch.
        if (w.progress >= 0.70f &&
            (!w.title.tv || (w.season >= 0 && w.episode >= 0))) {
            // Movies and episodes both override an earlier manual unwatched marker.
            val marker = json(w.title).put("season", w.season).put("episode", w.episode)
                .put("watched", true)
            val markers = read(context, "watched").filterNot {
                watchKey(it) == k
            }
            write(context, "watched", listOf(marker) + markers)
        }
    }

    fun forget(context: Context, t: Title) {
        write(context, "history", read(context, "history").filterNot { same(it, t) })
    }

    fun myList(context: Context): List<Title> = read(context, "list").map { title(it) }
    fun listed(context: Context, t: Title): Boolean = read(context, "list").any { same(it, t) }
    fun toggle(context: Context, t: Title) {
        val rest = read(context, "list").filterNot { same(it, t) }
        write(context, "list", if (listed(context, t)) rest else listOf(json(t)) + rest)
    }
}

/** Shared, descriptive watched-status menu for titles, seasons and episodes. */
fun showWatchActions(context: Context, title: Title, season: Int = -1, episode: Int = -1, episodeName: String = "", changed: () -> Unit = {}) {
    val isEpisode = title.tv && season >= 0 && episode >= 0
    val isSeason = title.tv && season >= 0 && episode < 0
    val showMarked = title.tv && Library.isMarkedWatched(context, title)
    val itemMarked = Library.isMarkedWatched(context, title, season, episode)
    val content = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        setPadding(dp(context, 20), dp(context, 4), dp(context, 20), dp(context, 4))
    }
    val dialog = AlertDialog.Builder(context)
        .setTitle("Watched status")
        .setView(content)
        .setNegativeButton("Cancel", null)
        .create()

    fun addOption(label: String, description: String? = null, action: () -> Unit) {
        val row = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(context, 4), dp(context, 13), dp(context, 4), dp(context, 13))
            val value = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
            background = context.getDrawable(value.resourceId)
            setOnClickListener {
                dialog.dismiss()
                action()
                changed()
            }
        }
        fun themedTextColor(attribute: Int, fallback: Int): Int {
            val values = context.obtainStyledAttributes(intArrayOf(attribute))
            return try { values.getColor(0, fallback) } finally { values.recycle() }
        }
        row.addView(android.widget.TextView(context).apply {
            text = label
            textSize = 16f
            setTextColor(themedTextColor(android.R.attr.textColorPrimary, android.graphics.Color.WHITE))
        })
        if (description != null) row.addView(android.widget.TextView(context).apply {
            text = description
            textSize = 12f
            setTextColor(themedTextColor(android.R.attr.textColorSecondary, android.graphics.Color.LTGRAY))
            setPadding(0, dp(context, 3), 0, 0)
        })
        content.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2))
    }

    if (isEpisode) {
        if (showMarked) {
            addOption("Mark whole show as unwatched", "All episodes will become unwatched") {
                Library.markUnwatched(context, title)
            }
        } else {
            addOption(if (itemMarked) "Mark episode as unwatched" else "Mark episode as watched") {
                if (itemMarked) Library.markUnwatched(context, title, season, episode)
                else Library.markWatched(context, title, season, episode, episodeName)
            }
            addOption("Mark whole show as watched", "All episodes will be marked as watched") {
                Library.markWatched(context, title)
            }
        }
    } else if (isSeason) {
        addOption(
            if (itemMarked) "Mark season as unwatched" else "Mark season as watched",
            "Applies to every episode in this season and clears its old playback progress.",
        ) {
            if (itemMarked) Library.markUnwatched(context, title, season, -1)
            else Library.markWatched(context, title, season, -1)
        }
        addOption(
            if (showMarked) "Mark whole show as unwatched" else "Mark whole show as watched",
            "Applies to every season and episode.",
        ) {
            if (showMarked) Library.markUnwatched(context, title)
            else Library.markWatched(context, title)
        }
    } else if (title.tv) {
        addOption(if (showMarked) "Mark whole show as unwatched" else "Mark whole show as watched",
            "All episodes will be ${if (showMarked) "marked as unwatched" else "marked as watched"}") {
            if (showMarked) Library.markUnwatched(context, title)
            else Library.markWatched(context, title)
        }
    } else {
        addOption(if (itemMarked) "Mark movie as unwatched" else "Mark movie as watched") {
            if (itemMarked) Library.markUnwatched(context, title)
            else Library.markWatched(context, title)
        }
    }
    dialog.show()
}

private fun dp(context: Context, value: Int): Int =
    (value * context.resources.displayMetrics.density).toInt()
