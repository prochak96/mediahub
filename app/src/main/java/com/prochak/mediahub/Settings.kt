package com.prochak.mediahub

import android.content.Context

/** API keys, kept in this app's private storage on the device. */
object Settings {
    val keys = listOf(
        "tmdb_api_key", "torbox_key", "aiostreams",
        "mdblist_api_key", "omdb_api_key", "theintrodb_api_key",
        "opensubtitles_api_key", "opensubtitles_username", "opensubtitles_password", "llm_access_token",
    )

    /** yes/no options, named as in mediahub.conf; "autoskip" is off unless turned on. */
    fun on(context: Context, key: String): Boolean =
        get(context, key).ifEmpty { if (key == "autoskip") "no" else "yes" } == "yes"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun get(context: Context, key: String): String = prefs(context).getString(key, "")!!

    fun set(context: Context, key: String, value: String) =
        prefs(context).edit().putString(key, value.trim()).apply()

    fun recentSearches(context: Context): List<String> =
        prefs(context).getString("searches", "")!!.split('\n').filter { it.isNotEmpty() }

    fun addSearch(context: Context, query: String) {
        val clean = query.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return
        val list = (listOf(clean) + recentSearches(context).filter { !it.equals(clean, true) }).take(5)
        prefs(context).edit().putString("searches", list.joinToString("\n")).apply()
    }

    fun removeSearch(context: Context, query: String) {
        val list = recentSearches(context).filterNot { it.equals(query, true) }
        prefs(context).edit().putString("searches", list.joinToString("\n")).apply()
    }

    fun clearSearches(context: Context) {
        prefs(context).edit().remove("searches").apply()
    }
}
