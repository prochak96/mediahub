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
    val finished: Boolean get() = progress > 0.92f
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
        .filter { (it.started || (it.title.tv && it.finished)) && !isMarkedWatched(context, it.title, it.season, it.episode) }
        .distinctBy { key(it.title, it.season, it.episode) }

    fun progress(context: Context, t: Title, season: Int, episode: Int): Watched? = history(context)
        .firstOrNull { it.title.tv == t.tv && it.title.id == t.id && it.season == season && it.episode == episode }

    fun isMarkedWatched(context: Context, t: Title, season: Int = -1, episode: Int = -1): Boolean {
        val entries = read(context, "watched")
        val exact = key(t, season, episode)
        if (entries.any { watchKey(it) == exact }) return true
        // A show-level marker also marks every episode as watched.
        return t.tv && season >= 0 && entries.any { watchKey(it) == key(t, -1, -1) }
    }

    fun markWatched(context: Context, t: Title, season: Int = -1, episode: Int = -1, name: String = "") {
        val entry = json(t).put("season", season).put("episode", episode).put("episodeName", name)
        val showLevel = t.tv && season < 0 && episode < 0
        val watched = read(context, "watched")
            .filterNot {
                if (showLevel) same(it, t) else watchKey(it) == key(t, season, episode)
            }
        write(context, "watched", listOf(entry) + watched)
        // A show-level action clears all stale episode progress; an episode action clears only itself.
        write(context, "history", read(context, "history").filterNot {
            if (showLevel) same(it, t) else watchKey(it) == key(t, season, episode)
        })
    }

    fun markUnwatched(context: Context, t: Title, season: Int = -1, episode: Int = -1) {
        val showLevel = t.tv && season < 0 && episode < 0
        write(context, "watched", read(context, "watched").filterNot {
            if (showLevel) same(it, t)
            else watchKey(it) == key(t, season, episode) || watchKey(it) == key(t, -1, -1)
        })
        write(context, "history", read(context, "history").filterNot {
            if (showLevel) same(it, t) else watchKey(it) == key(t, season, episode)
        })
    }

    fun save(context: Context, w: Watched) {
        val k = key(w.title, w.season, w.episode)
        if (isMarkedWatched(context, w.title, w.season, w.episode)) return
        val entry = json(w.title).put("season", w.season).put("episode", w.episode)
            .put("episodeName", w.episodeName).put("position", w.position).put("duration", w.duration)
        val rest = read(context, "history").filterNot { watchKey(it) == k }
        write(context, "history", (listOf(entry) + rest).take(200))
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

/** Shared context menu for watched-state actions on any title or episode card. */
fun showWatchActions(context: Context, title: Title, season: Int = -1, episode: Int = -1, episodeName: String = "", changed: () -> Unit = {}) {
    val marked = Library.isMarkedWatched(context, title, season, episode)
    val choices = arrayOf(if (marked) "Mark as unwatched" else "Mark as watched")
    AlertDialog.Builder(context).setItems(choices) { _, _ ->
        if (marked) Library.markUnwatched(context, title, season, episode)
        else Library.markWatched(context, title, season, episode, episodeName)
        changed()
    }.show()
}
