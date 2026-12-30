package com.prochak.mediahub

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** A title travels between screens, and into storage, as these fields. */
fun Intent.putTitle(t: Title): Intent = putExtra("id", t.id).putExtra("tv", t.tv).putExtra("name", t.name)
    .putExtra("year", t.year).putExtra("rating", t.rating).putExtra("poster", t.poster)
    .putExtra("language", t.language).putExtra("backdrop", t.backdrop).putExtra("overview", t.overview)

fun Intent.title(): Title = Title(
    getIntExtra("id", 0), getBooleanExtra("tv", false), getStringExtra("name") ?: "",
    getStringExtra("year") ?: "", getDoubleExtra("rating", 0.0), getStringExtra("poster"),
    getStringExtra("language") ?: "en", getStringExtra("backdrop"), getStringExtra("overview") ?: "",
).also { Api.know(it) }

/** Where playback of a title stands. Season and episode are -1 for a film. */
data class Watched(
    val title: Title, val season: Int, val episode: Int, val episodeName: String,
    val position: Long, val duration: Long,
) {
    val progress: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val finished: Boolean get() = progress > 0.92f
    /** Far enough in to be worth resuming. */
    val started: Boolean get() = position > 60_000 && !finished
}

/** Watch history and My list, kept on the device. */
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

    private fun same(o: JSONObject, t: Title) = o.getInt("id") == t.id && o.getBoolean("tv") == t.tv

    private fun watched(o: JSONObject) = Watched(
        title(o), o.optInt("season", -1), o.optInt("episode", -1), o.optString("episodeName"),
        o.optLong("position"), o.optLong("duration"),
    )

    /** Newest first, one entry per film or episode. */
    fun history(context: Context): List<Watched> = read(context, "history").map { watched(it) }

    /** The last thing played of each title, leaving out finished films. */
    fun continueWatching(context: Context): List<Watched> = history(context)
        .distinctBy { it.title.tv to it.title.id }
        .filter { it.started || (it.title.tv && it.finished) }

    fun progress(context: Context, t: Title, season: Int, episode: Int): Watched? = history(context)
        .firstOrNull { it.title.tv == t.tv && it.title.id == t.id && it.season == season && it.episode == episode }

    fun save(context: Context, w: Watched) {
        val entry = json(w.title).put("season", w.season).put("episode", w.episode)
            .put("episodeName", w.episodeName).put("position", w.position).put("duration", w.duration)
        val rest = read(context, "history").filterNot {
            same(it, w.title) && it.optInt("season", -1) == w.season && it.optInt("episode", -1) == w.episode
        }
        write(context, "history", (listOf(entry) + rest).take(100))
    }

    fun forget(context: Context, t: Title) =
        write(context, "history", read(context, "history").filterNot { same(it, t) })

    fun myList(context: Context): List<Title> = read(context, "list").map { title(it) }

    fun listed(context: Context, t: Title): Boolean = read(context, "list").any { same(it, t) }

    fun toggle(context: Context, t: Title) {
        val rest = read(context, "list").filterNot { same(it, t) }
        write(context, "list", if (listed(context, t)) rest else listOf(json(t)) + rest)
    }
}
